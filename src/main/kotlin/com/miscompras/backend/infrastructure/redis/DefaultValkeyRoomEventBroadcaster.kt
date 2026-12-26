package com.miscompras.backend.infrastructure.redis

import com.miscompras.backend.contracts.cache.CacheKeyBuilder
import com.miscompras.backend.contracts.common.AppError
import com.miscompras.backend.contracts.common.BackendDomainException
import com.miscompras.backend.contracts.common.InfrastructureError
import com.miscompras.backend.contracts.health.ComponentHealth
import com.miscompras.backend.contracts.health.HealthStatus
import com.miscompras.backend.contracts.realtime.RoomBroadcastMessage
import com.miscompras.backend.contracts.realtime.RoomEventBroadcaster
import com.miscompras.core.models.createCoreJson
import io.lettuce.core.RedisChannelHandler
import io.lettuce.core.RedisConnectionStateListener
import io.lettuce.core.pubsub.RedisPubSubAdapter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.future.await
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.measureTimedValue

/**
 * Valkey-backed [RoomEventBroadcaster] using separated command (`PUBLISH`) and dedicated
 * Pub/Sub (`SUBSCRIBE`) connections with per-channel synchronized registration and automatic
 * re-subscription on reconnect.
 */
class DefaultValkeyRoomEventBroadcaster(
    private val clientProvider: ValkeyClientProvider,
    private val keyBuilder: CacheKeyBuilder,
    private val json: Json = createCoreJson(),
) : RoomEventBroadcaster {
    private val logger = LoggerFactory.getLogger(DefaultValkeyRoomEventBroadcaster::class.java)
    private val subscribers = ConcurrentHashMap<String, CopyOnWriteArrayList<ProducerScope<RoomBroadcastMessage>>>()
    private val channelLocks = ConcurrentHashMap<String, Any>()

    @Volatile
    private var initialized: Boolean = false

    override val componentName: String = "valkey-pubsub"

    private fun ensureListenersRegistered() {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val pubSub = clientProvider.pubSubConnection
            pubSub.addListener(
                object : RedisPubSubAdapter<String, String>() {
                    override fun message(
                        channel: String?,
                        message: String?,
                    ) {
                        if (channel == null || message == null) return
                        val scopes = subscribers[channel] ?: return
                        runCatching { json.decodeFromString(RoomBroadcastMessage.serializer(), message) }
                            .onSuccess { broadcastMessage ->
                                scopes.forEach { scope -> scope.trySend(broadcastMessage) }
                            }.onFailure { ex ->
                                logger.warn("Failed to deserialize Valkey Pub/Sub message: {}", ex.javaClass.simpleName)
                            }
                    }
                },
            )
            clientProvider.addConnectionStateListener(
                object : RedisConnectionStateListener {
                    override fun onRedisConnected(
                        connection: RedisChannelHandler<*, *>?,
                        socketAddress: java.net.SocketAddress?,
                    ) {
                        if (connection !== pubSub) return
                        val activeChannels = subscribers.keys.toTypedArray()
                        if (activeChannels.isNotEmpty()) {
                            logger.warn(
                                "Valkey Pub/Sub reconnected; re-subscribing {} active room channel(s).",
                                activeChannels.size,
                            )
                            pubSub.async().subscribe(*activeChannels)
                        }
                    }
                },
            )
            initialized = true
        }
    }

    override suspend fun publish(
        roomId: String,
        message: RoomBroadcastMessage,
    ) {
        val channel = keyBuilder.roomEventsChannel(roomId)
        val payload = json.encodeToString(RoomBroadcastMessage.serializer(), message)
        try {
            clientProvider.commandConnection
                .async()
                .publish(channel, payload)
                .await()
        } catch (ex: CancellationException) {
            throw ex
        } catch (ex: Exception) {
            logger.warn("Valkey Pub/Sub publish failed: {}", ex.javaClass.simpleName)
            throw BackendDomainException(
                AppError.Infrastructure(
                    InfrastructureError.Unavailable(
                        component = "valkey-pubsub",
                        message = "Valkey Pub/Sub dependency is unavailable.",
                    ),
                ),
                cause = ex,
            )
        }
    }

    override fun subscribe(roomId: String): Flow<RoomBroadcastMessage> =
        callbackFlow {
            ensureListenersRegistered()
            val channel = keyBuilder.roomEventsChannel(roomId)
            val lock = channelLocks.computeIfAbsent(channel) { Any() }

            val firstSubscriberForChannel =
                synchronized(lock) {
                    val channelScopes = subscribers.computeIfAbsent(channel) { CopyOnWriteArrayList() }
                    val wasEmpty = channelScopes.isEmpty()
                    channelScopes.add(this)
                    wasEmpty
                }

            if (firstSubscriberForChannel) {
                try {
                    clientProvider.pubSubConnection
                        .async()
                        .subscribe(channel)
                        .await()
                } catch (ex: CancellationException) {
                    throw ex
                } catch (ex: Exception) {
                    logger.warn("Failed to subscribe to Valkey channel: {}", ex.javaClass.simpleName)
                }
            }

            awaitClose {
                val shouldUnsubscribe =
                    synchronized(lock) {
                        val channelScopes = subscribers[channel]
                        if (channelScopes != null) {
                            channelScopes.remove(this)
                            if (channelScopes.isEmpty()) {
                                subscribers.remove(channel, channelScopes)
                                channelLocks.remove(channel, lock)
                                true
                            } else {
                                false
                            }
                        } else {
                            false
                        }
                    }
                if (shouldUnsubscribe) {
                    runCatching {
                        clientProvider.pubSubConnection.async().unsubscribe(channel)
                    }.onFailure { ex ->
                        logger.debug("Ignoring error unsubscribing Valkey channel: {}", ex.javaClass.simpleName)
                    }
                }
            }
        }

    override suspend fun checkHealth(): ComponentHealth {
        val (ok, elapsed) = measureTimedValue { clientProvider.ping() }
        val status =
            if (ok) {
                HealthStatus.Healthy
            } else {
                HealthStatus.Unhealthy("Valkey Pub/Sub ping failed.")
            }
        return ComponentHealth(
            component = componentName,
            status = status,
            latencyMs = elapsed.inWholeMilliseconds,
        )
    }

    override fun close() {
        subscribers.clear()
        channelLocks.clear()
    }
}
