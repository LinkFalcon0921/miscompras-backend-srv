package com.miscompras.backend.application.services

import com.miscompras.backend.contracts.auth.AnonymousSessionTtlPolicy
import com.miscompras.backend.contracts.auth.DeviceBindingStore
import com.miscompras.backend.contracts.common.AppError
import com.miscompras.backend.contracts.common.BackendDomainException
import com.miscompras.backend.contracts.common.ClockProvider
import com.miscompras.backend.contracts.config.PaginationLimitsConfig
import com.miscompras.backend.contracts.config.SseConfig
import com.miscompras.backend.contracts.domain.MemberRepository
import com.miscompras.backend.contracts.domain.RoomRepository
import com.miscompras.backend.contracts.domain.TimelineEventRecord
import com.miscompras.backend.contracts.domain.TimelineService
import com.miscompras.backend.contracts.persistence.TransactionMode
import com.miscompras.backend.contracts.persistence.TransactionRunner
import com.miscompras.backend.contracts.realtime.AuthorizedSseSession
import com.miscompras.backend.contracts.realtime.CardEditLockService
import com.miscompras.backend.contracts.realtime.CardEditLockSsePayload
import com.miscompras.backend.contracts.realtime.RoomBroadcastMessage
import com.miscompras.backend.contracts.realtime.RoomEventBroadcaster
import com.miscompras.backend.contracts.realtime.RoomRealtimeService
import com.miscompras.backend.contracts.realtime.SseStreamFrame
import com.miscompras.backend.contracts.security.AuthenticatedPrincipalPayload
import com.miscompras.core.contracts.ApiErrorCode
import com.miscompras.core.contracts.ApiLimits
import com.miscompras.core.contracts.RealtimeEventEnvelope
import com.miscompras.core.contracts.RealtimeHeartbeatPayload
import com.miscompras.core.contracts.RealtimeResyncRequiredPayload
import com.miscompras.core.contracts.SequencePageRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Default implementation of [RoomRealtimeService] enforcing:
 * - Pre-stream anti-IDOR membership and room-existence validation (`403`/`404`).
 * - Live-only default cursor when neither `Last-Event-ID` nor `afterSequence` is provided.
 * - Gapless replay subscribing to [RoomEventBroadcaster] before querying [TimelineService].
 * - Strict sequence continuity (`<=` dedup, `== +1` emit, `> +1` gap recovery or `resync_required`).
 * - Active stream closure on [RoomBroadcastMessage.MemberRevoked] (target user) and
 *   [RoomBroadcastMessage.RoomDeleted] (all subscribers).
 * - Periodic keep-alive heartbeats per [SseConfig.heartbeatIntervalSeconds].
 */
class DefaultRoomRealtimeService(
    private val transactionRunner: TransactionRunner,
    private val roomRepository: RoomRepository,
    private val memberRepository: MemberRepository,
    private val timelineService: TimelineService,
    private val roomEventBroadcaster: RoomEventBroadcaster,
    private val sseConfig: SseConfig,
    private val clockProvider: ClockProvider,
    private val cardEditLockService: CardEditLockService? = null,
    private val deviceBindingStore: DeviceBindingStore? = null,
    private val ttlPolicy: AnonymousSessionTtlPolicy? = null,
    private val sessionSseMonitor: DefaultAnonymousSessionSseMonitor? = null,
    private val liveBufferCapacity: Int = DEFAULT_LIVE_BUFFER_CAPACITY,
) : RoomRealtimeService {
    private val logger = LoggerFactory.getLogger(DefaultRoomRealtimeService::class.java)
    private val activeStreams = ConcurrentHashMap.newKeySet<Job>()
    private val closing = AtomicBoolean(false)

    init {
        require(liveBufferCapacity > 0) {
            "DefaultRoomRealtimeService.liveBufferCapacity must be > 0, got $liveBufferCapacity."
        }
    }

    override suspend fun authorizeStream(
        roomId: String,
        actorUserId: String,
        requestedAfterSequence: Long?,
    ): AuthorizedSseSession {
        if (roomId.isBlank()) {
            throw BackendDomainException(
                errorCode = ApiErrorCode.VALIDATION_ERROR,
                httpStatus = 422,
                message = "Room ID must not be blank.",
            )
        }
        if (requestedAfterSequence != null && requestedAfterSequence < 0L) {
            throw BackendDomainException(
                errorCode = ApiErrorCode.VALIDATION_ERROR,
                httpStatus = 422,
                message = "SSE cursor sequence must be >= 0.",
            )
        }

        return transactionRunner.execute(mode = TransactionMode.ReadOnlyReplica()) {
            val anonSession = deviceBindingStore?.findByUserId(actorUserId)
            if (anonSession != null) {
                val now = clockProvider.nowEpochMillis()
                val isExpired =
                    ttlPolicy?.isExpired(anonSession.expiresAtEpochMs, now)
                        ?: (now >= anonSession.expiresAtEpochMs)
                if (anonSession.revokedAtEpochMs != null || isExpired) {
                    throw BackendDomainException(
                        AppError.Unauthorized(
                            message = "Anonymous session has expired.",
                            details = mapOf("reason" to AuthenticatedPrincipalPayload.ERROR_CODE_ANONYMOUS_SESSION_EXPIRED),
                        ),
                    )
                }
            }

            memberRepository.findMember(roomId, actorUserId)
                ?: throw BackendDomainException(
                    errorCode = ApiErrorCode.FORBIDDEN,
                    httpStatus = 403,
                    message = "You are not an active member of this room.",
                )

            val room =
                roomRepository.findById(roomId, includeDeleted = false)
                    ?: throw BackendDomainException(
                        errorCode = ApiErrorCode.NOT_FOUND,
                        httpStatus = 404,
                        message = "Room not found.",
                    )

            val latestSequence = room.currentSequence
            val effectiveAfterSequence = requestedAfterSequence ?: latestSequence

            AuthorizedSseSession(
                roomId = roomId,
                actorUserId = actorUserId,
                afterSequence = effectiveAfterSequence,
                latestSequenceAtAdmission = latestSequence,
                sessionExpiresAtEpochMs = anonSession?.expiresAtEpochMs,
            )
        }
    }

    override fun streamEvents(session: AuthorizedSseSession): Flow<SseStreamFrame> =
        channelFlow {
            val streamJob = coroutineContext[Job]
            if (closing.get()) {
                return@channelFlow
            }
            if (streamJob != null) {
                activeStreams.add(streamJob)
                if (closing.get()) {
                    activeStreams.remove(streamJob)
                    return@channelFlow
                }
            }

            // Subscribe to live Pub/Sub BEFORE querying replay history so no events are missed
            // in the handoff window between historical replay and live streaming.
            // Bounded capacity protects heap under slow SSE consumers; dropped timeline events
            // are safely caught by strict sequence continuity recovery (`recoverSequenceGap`).
            val liveBuffer = Channel<RoomBroadcastMessage>(capacity = liveBufferCapacity)
            val subscriberJob =
                launch {
                    try {
                        roomEventBroadcaster.subscribe(session.roomId).collect { message ->
                            enqueueWithBackpressure(liveBuffer, message, session.roomId)
                        }
                    } finally {
                        liveBuffer.close()
                    }
                }

            val heartbeatJob =
                launch {
                    val intervalMs = sseConfig.heartbeatIntervalSeconds * MILLIS_PER_SECOND
                    while (isActive) {
                        delay(intervalMs)
                        send(
                            SseStreamFrame.Heartbeat(
                                RealtimeHeartbeatPayload(
                                    serverTimeEpochMs = clockProvider.nowEpochMillis(),
                                ),
                            ),
                        )
                    }
                }

            val expiresAtMs = session.sessionExpiresAtEpochMs
            val expirationJob =
                if (expiresAtMs != null && sessionSseMonitor != null) {
                    launch {
                        sessionSseMonitor.monitor(
                            expiresAtEpochMs = expiresAtMs,
                            emitFrame = { frame -> send(frame) },
                            onExpired = { liveBuffer.close() },
                        )
                    }
                } else {
                    null
                }

            try {
                var lastEmittedSequence = replayMissedEvents(session) { frame -> send(frame) }

                for (message in liveBuffer) {
                    when (message) {
                        is RoomBroadcastMessage.MemberRevoked -> {
                            if (message.revokedUserId == session.actorUserId) {
                                break
                            }
                        }

                        is RoomBroadcastMessage.RoomDeleted -> {
                            break
                        }

                        is RoomBroadcastMessage.CardEditLockUpdated -> {
                            send(
                                SseStreamFrame.CardEditLock(
                                    CardEditLockSsePayload(
                                        roomId = message.roomId,
                                        cardId = message.cardId,
                                        holderUserId = message.holderUserId,
                                        expiresAtEpochMs = message.expiresAtEpochMs,
                                    ),
                                ),
                            )
                        }

                        is RoomBroadcastMessage.TimelineEvent -> {
                            val envelope = message.envelope
                            val seq = envelope.sequenceNumber
                            when {
                                seq <= lastEmittedSequence -> {
                                    // Duplicate already emitted during replay or earlier live delivery.
                                }

                                seq == lastEmittedSequence + 1L -> {
                                    send(SseStreamFrame.TimelineEvent(envelope))
                                    lastEmittedSequence = seq
                                }

                                else -> {
                                    // Strict continuity gap detected (out-of-order Pub/Sub or buffer drop).
                                    lastEmittedSequence =
                                        recoverSequenceGap(
                                            session = session,
                                            lastEmittedSequence = lastEmittedSequence,
                                            incomingEnvelope = envelope,
                                        ) { frame -> send(frame) }
                                }
                            }
                        }
                    }
                }
            } finally {
                expirationJob?.cancel()
                heartbeatJob.cancel()
                subscriberJob.cancel()
                liveBuffer.close()
                if (streamJob != null) {
                    activeStreams.remove(streamJob)
                }
                if (cardEditLockService != null) {
                    withContext(kotlinx.coroutines.NonCancellable) {
                        cardEditLockService.releaseAllForUser(session.roomId, session.actorUserId)
                    }
                }
            }
        }

    override fun close() {
        if (closing.compareAndSet(false, true)) {
            val snapshot = activeStreams.toList()
            activeStreams.clear()
            snapshot.forEach { job ->
                job.cancel(CancellationException("RoomRealtimeService is shutting down."))
            }
        }
    }

    private fun enqueueWithBackpressure(
        liveBuffer: Channel<RoomBroadcastMessage>,
        message: RoomBroadcastMessage,
        roomId: String,
    ) {
        if (liveBuffer.trySend(message).isSuccess) return

        when (message) {
            is RoomBroadcastMessage.MemberRevoked,
            is RoomBroadcastMessage.RoomDeleted,
            is RoomBroadcastMessage.CardEditLockUpdated,
            -> {
                // Control signals must never be lost under backpressure: evict one buffered
                // timeline event to make room, or close the buffer if still full.
                liveBuffer.tryReceive()
                if (liveBuffer.trySend(message).isFailure) {
                    liveBuffer.close()
                }
            }

            is RoomBroadcastMessage.TimelineEvent -> {
                logger.debug(
                    "SSE live buffer full (capacity={}); dropping seq={} for roomId={} (will trigger gap resync).",
                    liveBufferCapacity,
                    message.envelope.sequenceNumber,
                    roomId,
                )
            }
        }
    }

    private suspend fun replayMissedEvents(
        session: AuthorizedSseSession,
        emitFrame: suspend (SseStreamFrame) -> Unit,
    ): Long {
        val latestSequence =
            maxOf(
                session.latestSequenceAtAdmission,
                timelineService.getLatestSequence(session.roomId, session.actorUserId),
            )
        if (latestSequence <= session.afterSequence) {
            return session.afterSequence
        }

        val lag = latestSequence - session.afterSequence
        if (lag > sseConfig.replayPageLimit) {
            emitFrame(
                SseStreamFrame.ResyncRequired(
                    RealtimeResyncRequiredPayload(
                        roomId = session.roomId,
                        fromSequence = session.afterSequence,
                        latestSequence = latestSequence,
                    ),
                ),
            )
            return latestSequence
        }

        val page =
            timelineService.listTimeline(
                roomId = session.roomId,
                actorUserId = session.actorUserId,
                page =
                    SequencePageRequest(
                        afterSequence = session.afterSequence,
                        limit = sseConfig.replayPageLimit,
                    ),
                limits = replayPaginationLimits(),
            )

        var cursor = session.afterSequence
        page.items.sortedBy { it.sequenceNumber }.forEach { record ->
            if (record.sequenceNumber > cursor) {
                emitFrame(SseStreamFrame.TimelineEvent(record.toRealtimeEventEnvelope()))
                cursor = record.sequenceNumber
            }
        }

        if (page.hasMore) {
            emitFrame(
                SseStreamFrame.ResyncRequired(
                    RealtimeResyncRequiredPayload(
                        roomId = session.roomId,
                        fromSequence = cursor,
                        latestSequence = latestSequence,
                    ),
                ),
            )
            return latestSequence
        }

        return cursor
    }

    private suspend fun recoverSequenceGap(
        session: AuthorizedSseSession,
        lastEmittedSequence: Long,
        incomingEnvelope: RealtimeEventEnvelope,
        emitFrame: suspend (SseStreamFrame) -> Unit,
    ): Long {
        val targetSeq = incomingEnvelope.sequenceNumber
        val gap = targetSeq - lastEmittedSequence
        if (gap > sseConfig.replayPageLimit) {
            emitFrame(
                SseStreamFrame.ResyncRequired(
                    RealtimeResyncRequiredPayload(
                        roomId = session.roomId,
                        fromSequence = lastEmittedSequence,
                        latestSequence = targetSeq,
                    ),
                ),
            )
            return targetSeq
        }

        val page =
            timelineService.listTimeline(
                roomId = session.roomId,
                actorUserId = session.actorUserId,
                page =
                    SequencePageRequest(
                        afterSequence = lastEmittedSequence,
                        limit = sseConfig.replayPageLimit,
                    ),
                limits = replayPaginationLimits(),
            )

        var cursor = lastEmittedSequence
        page.items
            .asSequence()
            .filter { it.sequenceNumber in (lastEmittedSequence + 1L)..targetSeq }
            .sortedBy { it.sequenceNumber }
            .forEach { record ->
                emitFrame(SseStreamFrame.TimelineEvent(record.toRealtimeEventEnvelope()))
                cursor = record.sequenceNumber
            }

        if (cursor < targetSeq) {
            emitFrame(SseStreamFrame.TimelineEvent(incomingEnvelope))
            cursor = targetSeq
        }
        return cursor
    }

    private fun replayPaginationLimits(): PaginationLimitsConfig {
        val maxLimit = maxOf(sseConfig.replayPageLimit, ApiLimits.MAX_TIMELINE_PAGE_SIZE)
        return PaginationLimitsConfig(
            defaultPageSize = sseConfig.replayPageLimit.coerceAtMost(maxLimit),
            maxPageSize = maxLimit,
        )
    }

    private companion object {
        const val MILLIS_PER_SECOND: Long = 1_000L
        const val DEFAULT_LIVE_BUFFER_CAPACITY: Int = 256
    }
}

internal fun TimelineEventRecord.toRealtimeEventEnvelope(): RealtimeEventEnvelope =
    RealtimeEventEnvelope(
        eventId = id,
        roomId = roomId,
        sequenceNumber = sequenceNumber,
        action = eventType,
        encryptedPayload = encryptedPayload,
        occurredAtEpochMs = occurredAtEpochMs,
    )
