package com.miscompras.backend.infrastructure.redis

import com.miscompras.backend.contracts.cache.CacheKeyBuilder
import com.miscompras.backend.contracts.common.AppError
import com.miscompras.backend.contracts.common.BackendDomainException
import com.miscompras.backend.contracts.common.ClockProvider
import com.miscompras.backend.contracts.common.InfrastructureError
import com.miscompras.backend.contracts.domain.IdempotencyAcquireResult
import com.miscompras.backend.contracts.domain.IdempotencyRecord
import com.miscompras.backend.contracts.domain.IdempotencyState
import com.miscompras.backend.contracts.domain.IdempotencyStore
import com.miscompras.core.models.createCoreJson
import io.lettuce.core.RedisCommandTimeoutException
import io.lettuce.core.ScriptOutputType
import io.lettuce.core.SetArgs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.future.await
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory

/**
 * Valkey-backed [IdempotencyStore] using atomic `SET NX EX` acquisition and Lua
 * compare-and-set / compare-and-delete scripts keyed by `ownerToken`.
 */
class DefaultValkeyIdempotencyStore(
    private val clientProvider: ValkeyClientProvider,
    private val keyBuilder: CacheKeyBuilder,
    private val clockProvider: ClockProvider,
    private val json: Json = createCoreJson(),
) : IdempotencyStore {
    private val logger = LoggerFactory.getLogger(DefaultValkeyIdempotencyStore::class.java)

    override suspend fun acquire(
        idempotencyKey: String,
        actorId: String,
        routeKey: String,
        requestHash: String,
        ownerToken: String,
        inProgressTtlSeconds: Long,
    ): IdempotencyAcquireResult {
        val redisKey = keyBuilder.idempotencyKey(actorId, idempotencyKey)
        val now = clockProvider.nowEpochMillis()
        val inProgressEntry =
            StoredIdempotencyEntry(
                idempotencyKey = idempotencyKey,
                actorId = actorId,
                routeKey = routeKey,
                requestHash = requestHash,
                state = IdempotencyState.IN_PROGRESS.name,
                ownerToken = ownerToken,
                responseStatus = 0,
                responseBodyJson = "",
                createdAtEpochMs = now,
                expiresAtEpochMs = now + (inProgressTtlSeconds * 1_000L),
            )
        val encoded = json.encodeToString(inProgressEntry)
        val args = SetArgs.Builder.nx().ex(inProgressTtlSeconds.coerceAtLeast(1L))

        return executeValkey {
            val async = clientProvider.commandConnection.async()
            val setResult = async.set(redisKey, encoded, args).await()
            if ("OK".equals(setResult, ignoreCase = true)) {
                return@executeValkey IdempotencyAcquireResult.Acquired(ownerToken)
            }

            // Key exists; inspect stored state (retry SET NX once if it expired right before GET)
            var existingRaw = async.get(redisKey).await()
            if (existingRaw == null) {
                val retrySet = async.set(redisKey, encoded, args).await()
                if ("OK".equals(retrySet, ignoreCase = true)) {
                    return@executeValkey IdempotencyAcquireResult.Acquired(ownerToken)
                }
                existingRaw = async.get(redisKey).await()
            }

            if (existingRaw == null) {
                return@executeValkey IdempotencyAcquireResult.InProgress(retryAfterSeconds = 1L)
            }

            val existing = json.decodeFromString<StoredIdempotencyEntry>(existingRaw)
            if (existing.requestHash != requestHash) {
                return@executeValkey IdempotencyAcquireResult.PayloadConflict()
            }

            when (IdempotencyState.valueOf(existing.state)) {
                IdempotencyState.IN_PROGRESS -> {
                    val pttlMs = async.pttl(redisKey).await() ?: 1_000L
                    val retryAfter = ((pttlMs + 999L) / 1_000L).coerceAtLeast(1L)
                    IdempotencyAcquireResult.InProgress(retryAfterSeconds = retryAfter)
                }

                IdempotencyState.COMPLETED -> IdempotencyAcquireResult.Completed(existing.toRecord())
            }
        }
    }

    override suspend fun complete(
        idempotencyKey: String,
        actorId: String,
        routeKey: String,
        ownerToken: String,
        record: IdempotencyRecord,
        completedTtlSeconds: Long,
    ): Boolean {
        val redisKey = keyBuilder.idempotencyKey(actorId, idempotencyKey)
        val encoded = json.encodeToString(record.toStoredEntry())
        return executeValkey {
            val result =
                clientProvider.commandConnection
                    .async()
                    .eval<Long>(
                        COMPLETE_CAS_LUA,
                        ScriptOutputType.INTEGER,
                        arrayOf(redisKey),
                        ownerToken,
                        completedTtlSeconds.coerceAtLeast(1L).toString(),
                        encoded,
                    ).await()
            result == 1L
        }
    }

    override suspend fun release(
        idempotencyKey: String,
        actorId: String,
        routeKey: String,
        ownerToken: String,
    ): Boolean {
        val redisKey = keyBuilder.idempotencyKey(actorId, idempotencyKey)
        return executeValkey {
            val result =
                clientProvider.commandConnection
                    .async()
                    .eval<Long>(
                        RELEASE_CAD_LUA,
                        ScriptOutputType.INTEGER,
                        arrayOf(redisKey),
                        ownerToken,
                    ).await()
            result == 1L
        }
    }

    override suspend fun find(
        idempotencyKey: String,
        actorId: String,
        routeKey: String,
    ): IdempotencyRecord? {
        val redisKey = keyBuilder.idempotencyKey(actorId, idempotencyKey)
        return executeValkey {
            val raw =
                clientProvider.commandConnection
                    .async()
                    .get(redisKey)
                    .await() ?: return@executeValkey null
            json.decodeFromString<StoredIdempotencyEntry>(raw).toRecord()
        }
    }

    private suspend inline fun <T> executeValkey(block: suspend () -> T): T =
        try {
            block()
        } catch (ex: CancellationException) {
            throw ex
        } catch (ex: RedisCommandTimeoutException) {
            logger.warn("Valkey idempotency command timed out.")
            throw BackendDomainException(
                AppError.Infrastructure(
                    InfrastructureError.Timeout(
                        component = "valkey",
                        operation = "idempotency",
                        message = "Valkey idempotency operation timed out.",
                    ),
                ),
                cause = ex,
            )
        } catch (ex: Exception) {
            logger.warn("Valkey idempotency operation failed: {}", ex.javaClass.simpleName)
            throw BackendDomainException(
                AppError.Infrastructure(
                    InfrastructureError.Unavailable(
                        component = "valkey",
                        message = "Valkey idempotency dependency is unavailable.",
                    ),
                ),
                cause = ex,
            )
        }

    @Serializable
    private data class StoredIdempotencyEntry(
        val idempotencyKey: String,
        val actorId: String,
        val routeKey: String,
        val requestHash: String,
        val state: String,
        val ownerToken: String,
        val responseStatus: Int,
        val responseBodyJson: String,
        val createdAtEpochMs: Long,
        val expiresAtEpochMs: Long,
    ) {
        fun toRecord(): IdempotencyRecord =
            IdempotencyRecord(
                idempotencyKey = idempotencyKey,
                actorId = actorId,
                routeKey = routeKey,
                requestHash = requestHash,
                state = IdempotencyState.valueOf(state),
                ownerToken = ownerToken,
                responseStatus = responseStatus,
                responseBodyJson = responseBodyJson,
                createdAtEpochMs = createdAtEpochMs,
                expiresAtEpochMs = expiresAtEpochMs,
            )
    }

    private fun IdempotencyRecord.toStoredEntry(): StoredIdempotencyEntry =
        StoredIdempotencyEntry(
            idempotencyKey = idempotencyKey,
            actorId = actorId,
            routeKey = routeKey,
            requestHash = requestHash,
            state = state.name,
            ownerToken = ownerToken,
            responseStatus = responseStatus,
            responseBodyJson = responseBodyJson,
            createdAtEpochMs = createdAtEpochMs,
            expiresAtEpochMs = expiresAtEpochMs,
        )

    private companion object {
        val COMPLETE_CAS_LUA =
            """
            local cur = redis.call('GET', KEYS[1])
            if not cur then return 0 end
            local ok, decoded = pcall(cjson.decode, cur)
            if not ok or decoded['ownerToken'] ~= ARGV[1] then return 0 end
            redis.call('SET', KEYS[1], ARGV[3], 'EX', tonumber(ARGV[2]))
            return 1
            """.trimIndent()

        val RELEASE_CAD_LUA =
            """
            local cur = redis.call('GET', KEYS[1])
            if not cur then return 0 end
            local ok, decoded = pcall(cjson.decode, cur)
            if not ok or decoded['ownerToken'] ~= ARGV[1] then return 0 end
            return redis.call('DEL', KEYS[1])
            """.trimIndent()
    }
}
