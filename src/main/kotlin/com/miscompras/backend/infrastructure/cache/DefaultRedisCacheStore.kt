package com.miscompras.backend.infrastructure.cache

import io.lettuce.core.RedisClient
import io.lettuce.core.SetArgs
import io.lettuce.core.api.StatefulRedisConnection
import kotlinx.coroutines.reactive.awaitFirstOrNull
import kotlinx.coroutines.reactive.awaitSingle
import org.slf4j.LoggerFactory
import kotlin.time.Duration

class DefaultRedisCacheStore(
    private val redisClient: RedisClient,
) : CacheStore {
    private val logger = LoggerFactory.getLogger(DefaultRedisCacheStore::class.java)
    private val connection: StatefulRedisConnection<String, String> by lazy {
        redisClient.connect()
    }

    override suspend fun get(key: String): String? =
        connection.reactive().get(key).awaitFirstOrNull()

    override suspend fun set(
        key: String,
        value: String,
        ttl: Duration,
    ) {
        val args = SetArgs.Builder.px(ttl.inWholeMilliseconds.coerceAtLeast(1L))
        connection.reactive().set(key, value, args).awaitSingle()
    }

    override suspend fun delete(key: String): Boolean =
        (connection.reactive().del(key).awaitFirstOrNull() ?: 0L) > 0L

    override suspend fun ping(): Boolean =
        runCatching {
            connection.reactive().ping().awaitSingle().equals("PONG", ignoreCase = true)
        }.onFailure { ex ->
            logger.warn("Redis readiness check failed: {}", ex.message)
        }.getOrDefault(false)

    override fun close() {
        runCatching { connection.close() }
    }
}
