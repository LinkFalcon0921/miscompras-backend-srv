package com.miscompras.backend.contracts.realtime

import com.miscompras.backend.contracts.health.HealthCheckable
import com.miscompras.core.contracts.RealtimeEventEnvelope
import com.miscompras.core.contracts.RealtimeHeartbeatPayload
import com.miscompras.core.contracts.RealtimeResyncRequiredPayload
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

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
 * Internal server-side broadcast message transported over Valkey Pub/Sub or in-memory channels.
 *
 * Separates Zero-Knowledge opaque timeline events forwarded to SSE clients from internal control
 * signals (member revocation and room soft-deletion) intercepted by [RoomRealtimeService] to close
 * active SSE streams without emitting malformed frames.
 */
@Serializable
sealed interface RoomBroadcastMessage {
    val roomId: String

    @Serializable
    @SerialName("timeline_event")
    data class TimelineEvent(
        val envelope: RealtimeEventEnvelope,
    ) : RoomBroadcastMessage {
        override val roomId: String
            get() = envelope.roomId
    }

    @Serializable
    @SerialName("member_revoked")
    data class MemberRevoked(
        override val roomId: String,
        val revokedUserId: String,
        val occurredAtEpochMs: Long,
    ) : RoomBroadcastMessage

    @Serializable
    @SerialName("room_deleted")
    data class RoomDeleted(
        override val roomId: String,
        val occurredAtEpochMs: Long,
    ) : RoomBroadcastMessage
}

/**
 * Port for publishing and subscribing to real-time room broadcast messages over Valkey Pub/Sub
 * or in-memory channels, independent of the backing broker.
 */
interface RoomEventBroadcaster :
    AutoCloseable,
    HealthCheckable {
    suspend fun publish(
        roomId: String,
        message: RoomBroadcastMessage,
    )

    fun subscribe(roomId: String): Flow<RoomBroadcastMessage>
}

/**
 * Best-effort post-commit publishing port invoked by mutating domain services after
 * `TransactionRunner` commits. Implementations must never fail a committed mutation if the
 * pub/sub broker is temporarily unavailable.
 */
interface RealtimePublisherPort {
    suspend fun publishTimelineEvent(envelope: RealtimeEventEnvelope)

    suspend fun publishMemberRevoked(
        roomId: String,
        revokedUserId: String,
        occurredAtEpochMs: Long,
    )

    suspend fun publishRoomDeleted(
        roomId: String,
        occurredAtEpochMs: Long,
    )
}

/**
 * Pre-validated SSE admission ticket returned by [RoomRealtimeService.authorizeStream] before
 * HTTP streaming headers are committed.
 */
data class AuthorizedSseSession(
    val roomId: String,
    val actorUserId: String,
    val afterSequence: Long,
    val latestSequenceAtAdmission: Long,
) {
    init {
        require(roomId.isNotBlank()) { "AuthorizedSseSession.roomId must not be blank." }
        require(actorUserId.isNotBlank()) { "AuthorizedSseSession.actorUserId must not be blank." }
        require(afterSequence >= 0L) { "AuthorizedSseSession.afterSequence must be >= 0, got $afterSequence." }
        require(latestSequenceAtAdmission >= 0L) {
            "AuthorizedSseSession.latestSequenceAtAdmission must be >= 0, got $latestSequenceAtAdmission."
        }
    }
}

/**
 * Transport-agnostic SSE frame emitted by [RoomRealtimeService.streamEvents].
 */
sealed interface SseStreamFrame {
    data class TimelineEvent(
        val envelope: RealtimeEventEnvelope,
    ) : SseStreamFrame

    data class ResyncRequired(
        val payload: RealtimeResyncRequiredPayload,
    ) : SseStreamFrame

    data class Heartbeat(
        val payload: RealtimeHeartbeatPayload,
    ) : SseStreamFrame
}

/**
 * Domain service orchestrating Zero-Knowledge room SSE admission (anti-IDOR), gapless replay,
 * strict sequence continuity, live revocation, and periodic heartbeats.
 */
interface RoomRealtimeService : AutoCloseable {
    suspend fun authorizeStream(
        roomId: String,
        actorUserId: String,
        requestedAfterSequence: Long?,
    ): AuthorizedSseSession

    fun streamEvents(session: AuthorizedSseSession): Flow<SseStreamFrame>

    override fun close() {
        // Default no-op for test doubles; production implementations drain active streams.
    }
}
