package com.miscompras.backend.realtime

import com.miscompras.core.contracts.RoomEventEnvelope
import kotlinx.coroutines.flow.Flow

/**
 * Port for publishing and subscribing to real-time room events over SSE.
 */
interface RoomEventBroadcaster : AutoCloseable {
    suspend fun publish(
        roomId: String,
        envelope: RoomEventEnvelope,
    )

    fun subscribe(roomId: String): Flow<RoomEventEnvelope>
}
