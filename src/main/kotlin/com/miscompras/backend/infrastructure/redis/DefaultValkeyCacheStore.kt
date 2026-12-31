package com.miscompras.backend.infrastructure.redis

import com.miscompras.backend.contracts.cache.CacheEntryOptions
import com.miscompras.backend.contracts.cache.CacheStore
import com.miscompras.backend.contracts.common.AppError
import com.miscompras.backend.contracts.common.BackendDomainException
import com.miscompras.backend.contracts.common.InfrastructureError
import com.miscompras.backend.contracts.health.ComponentHealth
import com.miscompras.backend.contracts.health.HealthStatus
import io.lettuce.core.RedisCommandTimeoutException
import io.lettuce.core.SetArgs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.future.await
import org.slf4j.LoggerFactory
import kotlin.time.Duration
import kotlin.time.measureTimedValue

/**
 * Valkey-backed [CacheStore] using Lettuce async commands (`GET`, `SET ... EX`, `SET ... NX EX`,
 * `DEL`, `PING`).
 */
class DefaultValkeyCacheStore(
    private val clientProvider: ValkeyClientProvider,
) : CacheStore {
    private val logger = LoggerFactory.getLogger(DefaultValkeyCacheStore::class.java)

    override val componentName: String = "valkey-cache"

    override suspend fun get(key: String): String? =
        executeValkey {
            clientProvider.commandConnection
                .async()
                .get(key)
                .await()
        }

    override suspend fun set(
        key: String,
        value: String,
        ttl: Duration,
    ) {
        set(key = key, value = value, options = CacheEntryOptions(ttl = ttl, overwriteExisting = true))
    }

    override suspend fun set(
        key: String,
        value: String,
        options: CacheEntryOptions,
    ) {
        val ttlSeconds = options.ttl.inWholeSeconds.coerceAtLeast(1L)
        val args =
            if (options.overwriteExisting) {
                SetArgs.Builder.ex(ttlSeconds)
            } else {
                SetArgs.Builder.nx().ex(ttlSeconds)
            }
        executeValkey {
            clientProvider.commandConnection
                .async()
                .set(key, value, args)
                .await()
        }
    }

    override suspend fun delete(key: String): Boolean =
        executeValkey {
            (
                clientProvider.commandConnection
                    .async()
                    .del(key)
                    .await() ?: 0L
            ) > 0L
        }

    override suspend fun getAndDelete(key: String): String? =
        executeValkey {
            clientProvider.commandConnection
                .async()
                .getdel(key)
                .await()
        }

    override suspend fun ping(): Boolean = clientProvider.ping()

    override suspend fun checkHealth(): ComponentHealth {
        val (ok, elapsed) = measureTimedValue { ping() }
        val status =
            if (ok) {
                HealthStatus.Healthy
            } else {
                HealthStatus.Unhealthy("Valkey cache ping failed.")
            }
        return ComponentHealth(
            component = componentName,
            status = status,
            latencyMs = elapsed.inWholeMilliseconds,
        )
    }

    override fun close() {
        // Lifecycle managed by ValkeyClientProvider on ApplicationStopped
    }

    private suspend inline fun <T> executeValkey(block: suspend () -> T): T =
        try {
            block()
        } catch (ex: CancellationException) {
            throw ex
        } catch (ex: RedisCommandTimeoutException) {
            logger.warn("Valkey cache command timed out.")
            throw BackendDomainException(
                AppError.Infrastructure(
                    InfrastructureError.Timeout(
                        component = "valkey",
                        operation = "cache",
                        message = "Valkey cache operation timed out.",
                    ),
                ),
                cause = ex,
            )
        } catch (ex: Exception) {
            logger.warn("Valkey cache operation failed: {}", ex.javaClass.simpleName)
            throw BackendDomainException(
                AppError.Infrastructure(
                    InfrastructureError.Unavailable(
                        component = "valkey",
                        message = "Valkey cache dependency is unavailable.",
                    ),
                ),
                cause = ex,
            )
        }
}
