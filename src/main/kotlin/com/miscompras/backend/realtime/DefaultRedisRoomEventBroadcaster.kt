package com.miscompras.backend.realtime

import com.miscompras.backend.contracts.health.ComponentHealth
import com.miscompras.backend.contracts.health.HealthStatus
import com.miscompras.backend.contracts.realtime.BroadcastChannel
import com.miscompras.backend.contracts.realtime.RoomEventBroadcaster
import com.miscompras.core.contracts.RoomEventEnvelope
import com.miscompras.core.models.createCoreJson
import io.lettuce.core.RedisClient
import io.lettuce.core.pubsub.RedisPubSubAdapter
import io.lettuce.core.pubsub.StatefulRedisPubSubConnection
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.future.await
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import kotlin.time.measureTimedValue

class DefaultRedisRoomEventBroadcaster(
    private val redisClient: RedisClient,
    private val json: Json = createCoreJson(),
) : RoomEventBroadcaster {
    private val logger = LoggerFactory.getLogger(DefaultRedisRoomEventBroadcaster::class.java)

    override val componentName: String = "redis-pubsub"

    private val publisherConnection: StatefulRedisPubSubConnection<String, String> by lazy {
        redisClient.connectPubSub()
    }

    override suspend fun publish(
        roomId: String,
        envelope: RoomEventEnvelope,
    ) {
        val channel = BroadcastChannel.Room(roomId).key
        val payload = json.encodeToString(envelope)
        publisherConnection.async().publish(channel, payload).await()
    }

    override fun subscribe(roomId: String): Flow<RoomEventEnvelope> =
        callbackFlow {
            val channel = BroadcastChannel.Room(roomId).key
            val subscriberConnection = redisClient.connectPubSub()
            val listener =
                object : RedisPubSubAdapter<String, String>() {
                    override fun message(
                        ch: String?,
                        message: String?,
                    ) {
                        if (ch != channel || message == null) return
                        runCatching { json.decodeFromString<RoomEventEnvelope>(message) }
                            .onSuccess { envelope -> trySend(envelope) }
                            .onFailure { ex ->
                                logger.warn("Failed to deserialize SSE event on channel {}: {}", channel, ex.message)
                            }
                    }
                }

            subscriberConnection.addListener(listener)
            subscriberConnection.async().subscribe(channel)

            awaitClose {
                try {
                    subscriberConnection.sync().unsubscribe(channel)
                    subscriberConnection.removeListener(listener)
                    subscriberConnection.close()
                } catch (ex: Exception) {
                    logger.debug("Ignoring error closing Redis Pub/Sub subscriber: {}", ex.message)
                }
            }
        }

    override suspend fun checkHealth(): ComponentHealth {
        val (ok, elapsed) =
            measureTimedValue {
                runCatching {
                    publisherConnection
                        .async()
                        .ping()
                        .await()
                        .equals("PONG", ignoreCase = true)
                }.getOrDefault(false)
            }
        val status =
            if (ok) {
                HealthStatus.Healthy
            } else {
                HealthStatus.Unhealthy("Redis Pub/Sub ping failed.")
            }
        return ComponentHealth(
            component = componentName,
            status = status,
            latencyMs = elapsed.inWholeMilliseconds,
        )
    }

    override fun close() {
        try {
            publisherConnection.close()
        } catch (ex: Exception) {
            logger.debug("Ignoring error closing Redis Pub/Sub publisher: {}", ex.message)
        }
    }
}
