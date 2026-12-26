package com.miscompras.backend.infrastructure.redis

import com.miscompras.backend.contracts.config.RedisConfig
import io.lettuce.core.ClientOptions
import io.lettuce.core.RedisClient
import io.lettuce.core.RedisConnectionStateListener
import io.lettuce.core.RedisURI
import io.lettuce.core.SocketOptions
import io.lettuce.core.api.StatefulRedisConnection
import io.lettuce.core.pubsub.StatefulRedisPubSubConnection
import kotlinx.coroutines.CancellationException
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

    private val redisClientLazy: Lazy<RedisClient> =
        lazy {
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

    private val commandConnectionLazy: Lazy<StatefulRedisConnection<String, String>> =
        lazy {
            redisClientLazy.value.connect()
        }

    private val pubSubConnectionLazy: Lazy<StatefulRedisPubSubConnection<String, String>> =
        lazy {
            redisClientLazy.value.connectPubSub()
        }

    override val commandConnection: StatefulRedisConnection<String, String>
        get() = commandConnectionLazy.value

    override val pubSubConnection: StatefulRedisPubSubConnection<String, String>
        get() = pubSubConnectionLazy.value

    override fun addConnectionStateListener(listener: RedisConnectionStateListener) {
        redisClientLazy.value.addListener(listener)
    }

    override suspend fun ping(): Boolean =
        try {
            commandConnection
                .async()
                .ping()
                .await()
                .equals("PONG", ignoreCase = true)
        } catch (ex: CancellationException) {
            throw ex
        } catch (ex: Exception) {
            logger.warn("Valkey readiness ping failed: {}", ex.javaClass.simpleName)
            false
        }

    override fun close() {
        if (pubSubConnectionLazy.isInitialized()) {
            runCatching { pubSubConnectionLazy.value.close() }
                .onFailure { ex ->
                    logger.debug("Ignoring error closing Valkey Pub/Sub connection: {}", ex.javaClass.simpleName)
                }
        }
        if (commandConnectionLazy.isInitialized()) {
            runCatching { commandConnectionLazy.value.close() }
                .onFailure { ex ->
                    logger.debug("Ignoring error closing Valkey command connection: {}", ex.javaClass.simpleName)
                }
        }
        if (redisClientLazy.isInitialized()) {
            runCatching { redisClientLazy.value.shutdown() }
                .onFailure { ex ->
                    logger.debug("Ignoring error shutting down Valkey client: {}", ex.javaClass.simpleName)
                }
        }
    }
}
