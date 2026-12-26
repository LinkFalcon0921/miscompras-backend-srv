package com.miscompras.backend.application.services

import com.miscompras.backend.contracts.realtime.RealtimePublisherPort
import com.miscompras.backend.contracts.realtime.RoomBroadcastMessage
import com.miscompras.backend.contracts.realtime.RoomEventBroadcaster
import com.miscompras.core.contracts.RealtimeEventEnvelope
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory

/**
 * Best-effort post-commit publisher bridging mutating domain services with [RoomEventBroadcaster].
 *
 * Non-cancellation failures are logged with non-sensitive metadata (`roomId`, `sequenceNumber`,
 * `action`, exception type) and never rethrown so committed database transactions are never
 * reported as 500 errors; SSE clients recover missed events via sequence replay.
 * [CancellationException] is always rethrown to preserve structured concurrency.
 */
class DefaultRealtimePublisher(
    private val roomEventBroadcaster: RoomEventBroadcaster,
) : RealtimePublisherPort {
    private val logger = LoggerFactory.getLogger(DefaultRealtimePublisher::class.java)

    override suspend fun publishTimelineEvent(envelope: RealtimeEventEnvelope) {
        try {
            roomEventBroadcaster.publish(
                roomId = envelope.roomId,
                message = RoomBroadcastMessage.TimelineEvent(envelope),
            )
        } catch (ex: CancellationException) {
            throw ex
        } catch (ex: Exception) {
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
        try {
            roomEventBroadcaster.publish(
                roomId = roomId,
                message =
                    RoomBroadcastMessage.MemberRevoked(
                        roomId = roomId,
                        revokedUserId = revokedUserId,
                        occurredAtEpochMs = occurredAtEpochMs,
                    ),
            )
        } catch (ex: CancellationException) {
            throw ex
        } catch (ex: Exception) {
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
        try {
            roomEventBroadcaster.publish(
                roomId = roomId,
                message =
                    RoomBroadcastMessage.RoomDeleted(
                        roomId = roomId,
                        occurredAtEpochMs = occurredAtEpochMs,
                    ),
            )
        } catch (ex: CancellationException) {
            throw ex
        } catch (ex: Exception) {
            logger.warn(
                "Best-effort realtime publish failed [kind=room_deleted, roomId={}, error={}]",
                roomId,
                ex.javaClass.simpleName,
            )
        }
    }
}
