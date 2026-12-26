package com.miscompras.backend.infrastructure.redis

import com.miscompras.backend.contracts.cache.CacheKeyBuilder
import com.miscompras.backend.contracts.common.AppError
import com.miscompras.backend.contracts.common.BackendDomainException
import com.miscompras.backend.contracts.common.InfrastructureError
import com.miscompras.backend.contracts.health.ComponentHealth
import com.miscompras.backend.contracts.health.HealthStatus
import com.miscompras.backend.contracts.security.DistributedRateLimitStore
import com.miscompras.backend.contracts.security.RateLimitDecision
import io.lettuce.core.ScriptOutputType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.future.await
import org.slf4j.LoggerFactory
import kotlin.time.measureTimedValue

/**
 * Valkey-backed [DistributedRateLimitStore] using an atomic Lua `INCR` + `PEXPIRE`
 * window counter returning `{count, pttlMs}` to prevent orphan keys without TTL.
 */
class DefaultValkeyRateLimitStore(
    private val clientProvider: ValkeyClientProvider,
    private val keyBuilder: CacheKeyBuilder,
) : DistributedRateLimitStore {
    private val logger = LoggerFactory.getLogger(DefaultValkeyRateLimitStore::class.java)

    override val componentName: String = "valkey-ratelimit"

    override suspend fun checkAndIncrement(
        bucket: String,
        subject: String,
        limit: Int,
        windowSeconds: Long,
    ): RateLimitDecision {
        val redisKey = keyBuilder.rateLimitKey(bucket, subject)
        val windowMs = (windowSeconds.coerceAtLeast(1L)) * 1_000L

        val result =
            try {
                clientProvider.commandConnection
                    .async()
                    .eval<List<Long>>(
                        INCREMENT_WINDOW_LUA,
                        ScriptOutputType.MULTI,
                        arrayOf(redisKey),
                        windowMs.toString(),
                    ).await()
            } catch (ex: CancellationException) {
                throw ex
            } catch (ex: Exception) {
                logger.warn("Valkey rate-limit evaluation failed: {}", ex.javaClass.simpleName)
                throw BackendDomainException(
                    AppError.Infrastructure(
                        InfrastructureError.Unavailable(
                            component = "valkey",
                            message = "Valkey rate-limit dependency is unavailable.",
                        ),
                    ),
                    cause = ex,
                )
            }

        val count = result.getOrNull(0) ?: 1L
        val pttlMs = result.getOrNull(1) ?: windowMs
        val retryAfterSeconds = ((pttlMs + 999L) / 1_000L).coerceAtLeast(1L)
        return RateLimitDecision(
            allowed = count <= limit,
            currentCount = count,
            limit = limit,
            retryAfterSeconds = retryAfterSeconds,
        )
    }

    override suspend fun checkHealth(): ComponentHealth {
        val (ok, elapsed) = measureTimedValue { clientProvider.ping() }
        val status =
            if (ok) {
                HealthStatus.Healthy
            } else {
                HealthStatus.Unhealthy("Valkey rate-limit ping failed.")
            }
        return ComponentHealth(
            component = componentName,
            status = status,
            latencyMs = elapsed.inWholeMilliseconds,
        )
    }

    override fun close() {
        // Lifecycle managed by ValkeyClientProvider on ApplicationStopping
    }

    private companion object {
        val INCREMENT_WINDOW_LUA =
            """
            local current = redis.call('INCR', KEYS[1])
            if current == 1 then
                redis.call('PEXPIRE', KEYS[1], tonumber(ARGV[1]))
            end
            local pttl = redis.call('PTTL', KEYS[1])
            if pttl < 0 then
                redis.call('PEXPIRE', KEYS[1], tonumber(ARGV[1]))
                pttl = tonumber(ARGV[1])
            end
            return {current, pttl}
            """.trimIndent()
    }
}
