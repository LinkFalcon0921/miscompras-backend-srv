package com.miscompras.backend.realtime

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

class DefaultRedisRoomEventBroadcaster(
    private val redisClient: RedisClient,
    private val json: Json = createCoreJson(),
) : RoomEventBroadcaster {
    private val logger = LoggerFactory.getLogger(DefaultRedisRoomEventBroadcaster::class.java)

    private val publisherConnection: StatefulRedisPubSubConnection<String, String> by lazy {
        redisClient.connectPubSub()
    }

    override suspend fun publish(
        roomId: String,
        envelope: RoomEventEnvelope,
    ) {
        val channel = channelFor(roomId)
        val payload = json.encodeToString(envelope)
        publisherConnection.async().publish(channel, payload).await()
    }

    override fun subscribe(roomId: String): Flow<RoomEventEnvelope> =
        callbackFlow {
            val channel = channelFor(roomId)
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
                runCatching {
                    subscriberConnection.sync().unsubscribe(channel)
                    subscriberConnection.removeListener(listener)
                    subscriberConnection.close()
                }.getOrNull()
            }
        }

    override fun close() {
        runCatching { publisherConnection.close() }.getOrNull()
    }

    private fun channelFor(roomId: String): String = "room:$roomId:events"
}
