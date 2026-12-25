package com.miscompras.backend.application.services

import com.miscompras.backend.contracts.realtime.RealtimePublisherPort
import com.miscompras.backend.contracts.realtime.RoomBroadcastMessage
import com.miscompras.backend.contracts.realtime.RoomEventBroadcaster
import com.miscompras.core.contracts.RealtimeEventEnvelope
import org.slf4j.LoggerFactory

/**
 * Best-effort post-commit publisher bridging mutating domain services with [RoomEventBroadcaster].
 *
 * Failures are logged with non-sensitive metadata (`roomId`, `sequenceNumber`, `action`, exception
 * type) and never rethrown so committed database transactions are never reported as 500 errors;
 * SSE clients recover missed events via sequence replay.
 */
class DefaultRealtimePublisher(
    private val roomEventBroadcaster: RoomEventBroadcaster,
) : RealtimePublisherPort {
    private val logger = LoggerFactory.getLogger(DefaultRealtimePublisher::class.java)

    override suspend fun publishTimelineEvent(envelope: RealtimeEventEnvelope) {
        runCatching {
            roomEventBroadcaster.publish(
                roomId = envelope.roomId,
                message = RoomBroadcastMessage.TimelineEvent(envelope),
            )
        }.onFailure { ex ->
            logger.warn(
                "Best-effort realtime publish failed [kind=timeline_event, roomId={}, seq={}, action={}, error={}]",
                envelope.roomId,
                envelope.sequenceNumber,
                envelope.action,
                ex.javaClass.simpleName,
            )
        }
    }

    override suspend fun publishMemberRevoked(
        roomId: String,
        revokedUserId: String,
        occurredAtEpochMs: Long,
    ) {
        runCatching {
            roomEventBroadcaster.publish(
                roomId = roomId,
                message =
                    RoomBroadcastMessage.MemberRevoked(
                        roomId = roomId,
                        revokedUserId = revokedUserId,
                        occurredAtEpochMs = occurredAtEpochMs,
                    ),
            )
        }.onFailure { ex ->
            logger.warn(
                "Best-effort realtime publish failed [kind=member_revoked, roomId={}, error={}]",
                roomId,
                ex.javaClass.simpleName,
            )
        }
    }

    override suspend fun publishRoomDeleted(
        roomId: String,
        occurredAtEpochMs: Long,
    ) {
        runCatching {
            roomEventBroadcaster.publish(
                roomId = roomId,
                message =
                    RoomBroadcastMessage.RoomDeleted(
                        roomId = roomId,
                        occurredAtEpochMs = occurredAtEpochMs,
                    ),
            )
        }.onFailure { ex ->
            logger.warn(
                "Best-effort realtime publish failed [kind=room_deleted, roomId={}, error={}]",
                roomId,
                ex.javaClass.simpleName,
            )
        }
    }
}
