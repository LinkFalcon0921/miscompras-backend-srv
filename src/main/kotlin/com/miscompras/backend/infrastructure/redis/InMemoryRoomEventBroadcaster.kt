package com.miscompras.backend.infrastructure.redis

import com.miscompras.backend.application.services.CacheKeyBuilder
import com.miscompras.backend.contracts.health.ComponentHealth
import com.miscompras.backend.contracts.health.HealthStatus
import com.miscompras.backend.contracts.realtime.RoomBroadcastMessage
import com.miscompras.backend.contracts.realtime.RoomEventBroadcaster
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.onCompletion
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Thread-safe in-memory [RoomEventBroadcaster] backed by [MutableSharedFlow] per room channel
 * when `REDIS_ENABLED=false`. Automatically prunes empty channels when the last subscriber disconnects.
 */
class InMemoryRoomEventBroadcaster(
    private val keyBuilder: CacheKeyBuilder,
) : RoomEventBroadcaster {
    private data class ChannelEntry(
        val flow: MutableSharedFlow<RoomBroadcastMessage> = MutableSharedFlow(extraBufferCapacity = 64),
        val activeSubscribers: AtomicInteger = AtomicInteger(0),
    )

    private val channels = ConcurrentHashMap<String, ChannelEntry>()
    private val channelLocks = ConcurrentHashMap<String, Any>()

    override val componentName: String = "in-memory-pubsub"

    override suspend fun publish(
        roomId: String,
        message: RoomBroadcastMessage,
    ) {
        val channel = keyBuilder.roomEventsChannel(roomId)
        channels[channel]?.flow?.emit(message)
    }

    override fun subscribe(roomId: String): Flow<RoomBroadcastMessage> {
        val channel = keyBuilder.roomEventsChannel(roomId)
        val lock = channelLocks.computeIfAbsent(channel) { Any() }
        val entry =
            synchronized(lock) {
                val resolved = channels.computeIfAbsent(channel) { ChannelEntry() }
                resolved.activeSubscribers.incrementAndGet()
                resolved
            }
        return entry.flow.asSharedFlow().onCompletion {
            synchronized(lock) {
                if (entry.activeSubscribers.decrementAndGet() <= 0) {
                    channels.remove(channel, entry)
                    channelLocks.remove(channel, lock)
                }
            }
        }
    }

    override suspend fun checkHealth(): ComponentHealth =
        ComponentHealth(
            component = componentName,
            status = HealthStatus.Healthy,
            latencyMs = 0L,
        )

    override fun close() {
        channels.clear()
        channelLocks.clear()
    }
}
