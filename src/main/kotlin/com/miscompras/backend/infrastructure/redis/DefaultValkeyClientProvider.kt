package com.miscompras.backend.infrastructure.redis

import com.miscompras.backend.contracts.config.RedisConfig
import io.lettuce.core.ClientOptions
import io.lettuce.core.RedisClient
import io.lettuce.core.RedisConnectionStateListener
import io.lettuce.core.RedisURI
import io.lettuce.core.SocketOptions
import io.lettuce.core.api.StatefulRedisConnection
import io.lettuce.core.pubsub.StatefulRedisPubSubConnection
import kotlinx.coroutines.future.await
import org.slf4j.LoggerFactory
import java.time.Duration

/**
 * Manages Valkey/Redis Lettuce client and separated command vs. Pub/Sub connections.
 */
interface ValkeyClientProvider : AutoCloseable {
    val commandConnection: StatefulRedisConnection<String, String>
    val pubSubConnection: StatefulRedisPubSubConnection<String, String>

    fun addConnectionStateListener(listener: RedisConnectionStateListener)

    suspend fun ping(): Boolean
}

class DefaultValkeyClientProvider(
    private val redisConfig: RedisConfig,
) : ValkeyClientProvider {
    private val logger = LoggerFactory.getLogger(DefaultValkeyClientProvider::class.java)

    private val redisClient: RedisClient by lazy {
        val baseUri = RedisURI.create(redisConfig.uri)
        val uri =
            RedisURI
                .builder(baseUri)
                .withTimeout(Duration.ofMillis(redisConfig.commandTimeoutMs))
                .build()
        val clientOptions =
            ClientOptions
                .builder()
                .autoReconnect(true)
                .socketOptions(
                    SocketOptions
                        .builder()
                        .connectTimeout(Duration.ofMillis(redisConfig.connectTimeoutMs))
                        .build(),
                ).build()
        RedisClient.create(uri).apply {
            options = clientOptions
        }
    }

    override val commandConnection: StatefulRedisConnection<String, String> by lazy {
        redisClient.connect()
    }

    override val pubSubConnection: StatefulRedisPubSubConnection<String, String> by lazy {
        redisClient.connectPubSub()
    }

    override fun addConnectionStateListener(listener: RedisConnectionStateListener) {
        redisClient.addListener(listener)
    }

    override suspend fun ping(): Boolean =
        runCatching {
            commandConnection
                .async()
                .ping()
                .await()
                .equals("PONG", ignoreCase = true)
        }.onFailure { ex ->
            logger.warn("Valkey readiness ping failed: {}", ex.javaClass.simpleName)
        }.getOrDefault(false)

    override fun close() {
        runCatching { pubSubConnection.close() }
            .onFailure { ex -> logger.debug("Ignoring error closing Valkey Pub/Sub connection: {}", ex.javaClass.simpleName) }
        runCatching { commandConnection.close() }
            .onFailure { ex -> logger.debug("Ignoring error closing Valkey command connection: {}", ex.javaClass.simpleName) }
        runCatching { redisClient.shutdown() }
            .onFailure { ex -> logger.debug("Ignoring error shutting down Valkey client: {}", ex.javaClass.simpleName) }
    }
}
