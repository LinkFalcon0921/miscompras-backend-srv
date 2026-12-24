package com.miscompras.backend.contracts.realtime

import com.miscompras.backend.contracts.health.HealthCheckable
import com.miscompras.core.contracts.RoomEventEnvelope
import kotlinx.coroutines.flow.Flow

/**
 * Typed channel addressing for real-time event fan-out.
 */
sealed interface BroadcastChannel {
    val key: String

    data class Room(
        val roomId: String,
    ) : BroadcastChannel {
        init {
            require(roomId.isNotBlank()) { "BroadcastChannel.Room roomId must not be blank." }
        }

        override val key: String = "room:$roomId:events"
    }

    data object System : BroadcastChannel {
        override val key: String = "system:events"
    }
}

/**
 * Port for publishing and subscribing to real-time room events over SSE or other transports,
 * independent of the backing pub/sub broker (Redis, NATS, in-memory, etc.).
 */
interface RoomEventBroadcaster :
    AutoCloseable,
    HealthCheckable {
    suspend fun publish(
        roomId: String,
        envelope: RoomEventEnvelope,
    )

    fun subscribe(roomId: String): Flow<RoomEventEnvelope>
}
