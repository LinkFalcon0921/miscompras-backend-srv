package com.miscompras.backend.infrastructure.redis

import com.miscompras.backend.application.services.CacheKeyBuilder
import com.miscompras.backend.contracts.health.ComponentHealth
import com.miscompras.backend.contracts.health.HealthStatus
import com.miscompras.backend.contracts.realtime.RoomEventBroadcaster
import com.miscompras.core.contracts.RoomEventEnvelope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.util.concurrent.ConcurrentHashMap

/**
 * Thread-safe in-memory [RoomEventBroadcaster] backed by [MutableSharedFlow] per room channel
 * when `REDIS_ENABLED=false`.
 */
class InMemoryRoomEventBroadcaster(
    private val keyBuilder: CacheKeyBuilder,
) : RoomEventBroadcaster {
    private val channels = ConcurrentHashMap<String, MutableSharedFlow<RoomEventEnvelope>>()

    override val componentName: String = "in-memory-pubsub"

    override suspend fun publish(
        roomId: String,
        envelope: RoomEventEnvelope,
    ) {
        val channel = keyBuilder.roomEventsChannel(roomId)
        flowFor(channel).emit(envelope)
    }

    override fun subscribe(roomId: String): Flow<RoomEventEnvelope> {
        val channel = keyBuilder.roomEventsChannel(roomId)
        return flowFor(channel).asSharedFlow()
    }

    override suspend fun checkHealth(): ComponentHealth =
        ComponentHealth(
            component = componentName,
            status = HealthStatus.Healthy,
            latencyMs = 0L,
        )

    override fun close() {
        channels.clear()
    }

    private fun flowFor(channel: String): MutableSharedFlow<RoomEventEnvelope> =
        channels.computeIfAbsent(channel) {
            MutableSharedFlow(extraBufferCapacity = 64)
        }
}
