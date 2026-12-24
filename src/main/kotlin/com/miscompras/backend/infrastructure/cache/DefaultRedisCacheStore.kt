package com.miscompras.backend.infrastructure.cache

import com.miscompras.backend.contracts.cache.CacheStore
import com.miscompras.backend.contracts.health.ComponentHealth
import com.miscompras.backend.contracts.health.HealthStatus
import io.lettuce.core.RedisClient
import io.lettuce.core.SetArgs
import io.lettuce.core.api.StatefulRedisConnection
import kotlinx.coroutines.future.await
import org.slf4j.LoggerFactory
import kotlin.time.Duration
import kotlin.time.measureTimedValue

class DefaultRedisCacheStore(
    private val redisClient: RedisClient,
) : CacheStore {
    private val logger = LoggerFactory.getLogger(DefaultRedisCacheStore::class.java)
    private val connection: StatefulRedisConnection<String, String> by lazy {
        redisClient.connect()
    }

    override val componentName: String = "redis"

    override suspend fun get(key: String): String? = connection.async().get(key).await()

    override suspend fun set(
        key: String,
        value: String,
        ttl: Duration,
    ) {
        val args = SetArgs.Builder.px(ttl.inWholeMilliseconds.coerceAtLeast(1L))
        connection.async().set(key, value, args).await()
    }

    override suspend fun delete(key: String): Boolean = (connection.async().del(key).await() ?: 0L) > 0L

    override suspend fun ping(): Boolean =
        runCatching {
            connection
                .async()
                .ping()
                .await()
                .equals("PONG", ignoreCase = true)
        }.onFailure { ex ->
            logger.warn("Redis readiness check failed: {}", ex.message)
        }.getOrDefault(false)

    override suspend fun checkHealth(): ComponentHealth {
        val (ok, elapsed) = measureTimedValue { ping() }
        val status =
            if (ok) {
                HealthStatus.Healthy
            } else {
                HealthStatus.Unhealthy("Redis ping failed.")
            }
        return ComponentHealth(
            component = componentName,
            status = status,
            latencyMs = elapsed.inWholeMilliseconds,
        )
    }

    override fun close() {
        try {
            connection.close()
        } catch (ex: Exception) {
            logger.debug("Ignoring error closing Redis connection: {}", ex.message)
        }
    }
}
