package com.miscompras.backend.application.services

import com.miscompras.backend.contracts.common.BackendDomainException
import com.miscompras.backend.contracts.common.ClockProvider
import com.miscompras.backend.contracts.common.IdGenerator
import com.miscompras.backend.contracts.domain.CardRecord
import com.miscompras.backend.contracts.domain.CardRepository
import com.miscompras.backend.contracts.domain.CardService
import com.miscompras.backend.contracts.domain.CreateCardCommand
import com.miscompras.backend.contracts.domain.MemberRepository
import com.miscompras.backend.contracts.domain.RoomRepository
import com.miscompras.backend.contracts.domain.TimelineEventRecord
import com.miscompras.backend.contracts.domain.TimelineRepository
import com.miscompras.backend.contracts.domain.UpdateCardCommand
import com.miscompras.backend.contracts.persistence.TransactionMode
import com.miscompras.backend.contracts.persistence.TransactionRunner
import com.miscompras.backend.contracts.realtime.RealtimePublisherPort
import com.miscompras.backend.contracts.validation.ZeroKnowledgeGuard
import com.miscompras.core.contracts.ApiErrorCode
import com.miscompras.core.contracts.ApiLimits
import com.miscompras.core.contracts.RealtimeEventEnvelope
import com.miscompras.core.contracts.domain.LifecyclePolicyValidator

class DefaultCardService(
    private val transactionRunner: TransactionRunner,
    private val cardRepository: CardRepository,
    private val roomRepository: RoomRepository,
    private val memberRepository: MemberRepository,
    private val timelineRepository: TimelineRepository,
    private val zeroKnowledgeGuard: ZeroKnowledgeGuard,
    private val lifecyclePolicyValidator: LifecyclePolicyValidator,
    private val clockProvider: ClockProvider,
    private val idGenerator: IdGenerator,
    private val realtimePublisher: RealtimePublisherPort? = null,
) : CardService {
    override suspend fun createCard(command: CreateCardCommand): CardRecord {
        zeroKnowledgeGuard.validateEnvelope(command.encryptedEnvelope).requireAllowed()
        val now = clockProvider.nowEpochMillis()
        val cardId = idGenerator.nextId()
        val eventId = idGenerator.nextId()

        val (createdCard, envelope) =
            transactionRunner.execute(mode = TransactionMode.ReadWrite) {
                requireActiveMemberAndMutableRoom(command.roomId, command.actorUserId)

                val created =
                    cardRepository.create(
                        CardRecord(
                            id = cardId,
                            roomId = command.roomId,
                            createdByUserId = command.actorUserId,
                            encryptedEnvelope = command.encryptedEnvelope,
                            envelopeByteSize = command.encryptedEnvelope.byteLength,
                            schemaVersion = command.encryptedEnvelope.schemaVersion,
                            isImmutable = false,
                            createdAtEpochMs = now,
                            updatedAtEpochMs = now,
                            version = 1L,
                        ),
                    )

                val seq = roomRepository.incrementAndGetSequence(command.roomId)
                timelineRepository.append(
                    TimelineEventRecord(
                        id = eventId,
                        roomId = command.roomId,
                        actorUserId = command.actorUserId,
                        sequenceNumber = seq,
                        eventType = EVENT_CARD_CREATED,
                        targetEntityId = cardId,
                        encryptedPayload = command.encryptedEnvelope,
                        occurredAtEpochMs = now,
                    ),
                )
                created to
                    RealtimeEventEnvelope(
                        eventId = eventId,
                        roomId = command.roomId,
                        sequenceNumber = seq,
                        action = EVENT_CARD_CREATED,
                        encryptedPayload = command.encryptedEnvelope,
                        occurredAtEpochMs = now,
                    )
            }
        realtimePublisher?.publishTimelineEvent(envelope)
        return createdCard
    }

    override suspend fun getCard(
        roomId: String,
        cardId: String,
        actorUserId: String,
    ): CardRecord =
        transactionRunner.execute(mode = TransactionMode.ReadOnlyReplica()) {
            requireActiveMember(roomId, actorUserId)
            cardRepository.findById(roomId, cardId, includeDeleted = false)
                ?: throw BackendDomainException(
                    errorCode = ApiErrorCode.NOT_FOUND,
                    httpStatus = 404,
                    message = "Card not found.",
                )
        }

    override suspend fun listCards(
        roomId: String,
        actorUserId: String,
        includeDeleted: Boolean,
    ): List<CardRecord> =
        transactionRunner.execute(mode = TransactionMode.ReadOnlyReplica()) {
            requireActiveMember(roomId, actorUserId)
            cardRepository.listByRoom(roomId, includeDeleted = includeDeleted)
        }

    override suspend fun updateCard(command: UpdateCardCommand): CardRecord {
        zeroKnowledgeGuard.validateEnvelope(command.encryptedEnvelope).requireAllowed()
        val now = clockProvider.nowEpochMillis()
        val eventId = idGenerator.nextId()

        val (updatedCard, envelope) =
            transactionRunner.execute(mode = TransactionMode.ReadWrite) {
                requireActiveMemberAndMutableRoom(command.roomId, command.actorUserId)

                val existing =
                    cardRepository.findById(command.roomId, command.cardId, includeDeleted = true)
                        ?: throw BackendDomainException(
                            errorCode = ApiErrorCode.NOT_FOUND,
                            httpStatus = 404,
                            message = "Card not found.",
                        )

                if (existing.deletedAtEpochMs != null) {
                    throw BackendDomainException(
                        errorCode = ApiErrorCode.CONFLICT_DELETE_WINS,
                        httpStatus = 409,
                        message = "Card was already deleted; delete takes precedence over update.",
                    )
                }
                if (existing.isImmutable) {
                    throw BackendDomainException(
                        errorCode = ApiErrorCode.CARD_IMMUTABLE_RECORD,
                        httpStatus = 409,
                        message = "Card is immutable and cannot be modified.",
                    )
                }

                val updated =
                    cardRepository.update(
                        roomId = command.roomId,
                        cardId = command.cardId,
                        expectedVersion = command.expectedVersion,
                        encryptedEnvelope = command.encryptedEnvelope,
                        updatedAtEpochMs = now,
                    ) ?: throw BackendDomainException(
                        errorCode = ApiErrorCode.OPTIMISTIC_LOCK_CONFLICT,
                        httpStatus = 409,
                        message = "Card version conflict; please refresh and retry.",
                    )

                val seq = roomRepository.incrementAndGetSequence(command.roomId)
                timelineRepository.append(
                    TimelineEventRecord(
                        id = eventId,
                        roomId = command.roomId,
                        actorUserId = command.actorUserId,
                        sequenceNumber = seq,
                        eventType = EVENT_CARD_UPDATED,
                        targetEntityId = command.cardId,
                        encryptedPayload = command.encryptedEnvelope,
                        occurredAtEpochMs = now,
                    ),
                )
                updated to
                    RealtimeEventEnvelope(
                        eventId = eventId,
                        roomId = command.roomId,
                        sequenceNumber = seq,
                        action = EVENT_CARD_UPDATED,
                        encryptedPayload = command.encryptedEnvelope,
                        occurredAtEpochMs = now,
                    )
            }
        realtimePublisher?.publishTimelineEvent(envelope)
        return updatedCard
    }

    override suspend fun softDeleteCard(
        roomId: String,
        cardId: String,
        actorUserId: String,
        expectedVersion: Long,
    ): CardRecord {
        val now = clockProvider.nowEpochMillis()
        val cooldownUntil = now + ApiLimits.RESTORE_COOLDOWN_MAX_MS
        val eventId = idGenerator.nextId()

        val (deletedCard, envelope) =
            transactionRunner.execute(mode = TransactionMode.ReadWrite) {
                requireActiveMemberAndMutableRoom(roomId, actorUserId)

                val existing =
                    cardRepository.findById(roomId, cardId, includeDeleted = true)
                        ?: throw BackendDomainException(
                            errorCode = ApiErrorCode.NOT_FOUND,
                            httpStatus = 404,
                            message = "Card not found.",
                        )
                if (existing.isImmutable) {
                    throw BackendDomainException(
                        errorCode = ApiErrorCode.CARD_IMMUTABLE_RECORD,
                        httpStatus = 409,
                        message = "Immutable card cannot be deleted.",
                    )
                }

                val deleted =
                    cardRepository.softDelete(
                        roomId = roomId,
                        cardId = cardId,
                        expectedVersion = expectedVersion,
                        deletedAtEpochMs = now,
                        restoreCooldownUntilEpochMs = cooldownUntil,
                    ) ?: throw BackendDomainException(
                        errorCode = ApiErrorCode.OPTIMISTIC_LOCK_CONFLICT,
                        httpStatus = 409,
                        message = "Card version conflict while deleting.",
                    )

                val seq = roomRepository.incrementAndGetSequence(roomId)
                timelineRepository.append(
                    TimelineEventRecord(
                        id = eventId,
                        roomId = roomId,
                        actorUserId = actorUserId,
                        sequenceNumber = seq,
                        eventType = EVENT_CARD_DELETED,
                        targetEntityId = cardId,
                        encryptedPayload = deleted.encryptedEnvelope,
                        occurredAtEpochMs = now,
                    ),
                )
                deleted to
                    RealtimeEventEnvelope(
                        eventId = eventId,
                        roomId = roomId,
                        sequenceNumber = seq,
                        action = EVENT_CARD_DELETED,
                        encryptedPayload = deleted.encryptedEnvelope,
                        occurredAtEpochMs = now,
                    )
            }
        realtimePublisher?.publishTimelineEvent(envelope)
        return deletedCard
    }

    override suspend fun restoreCard(
        roomId: String,
        cardId: String,
        actorUserId: String,
        expectedVersion: Long,
    ): CardRecord {
        val now = clockProvider.nowEpochMillis()
        val eventId = idGenerator.nextId()

        val (restoredCard, envelope) =
            transactionRunner.execute(mode = TransactionMode.ReadWrite) {
                requireActiveMemberAndMutableRoom(roomId, actorUserId)

                val existing =
                    cardRepository.findById(roomId, cardId, includeDeleted = true)
                        ?: throw BackendDomainException(
                            errorCode = ApiErrorCode.NOT_FOUND,
                            httpStatus = 404,
                            message = "Card not found.",
                        )

                lifecyclePolicyValidator
                    .canRestore(
                        isDeleted = existing.deletedAtEpochMs != null,
                        restoreCooldownUntilEpochMs = existing.restoreCooldownUntilEpochMs,
                        nowEpochMs = now,
                    ).requireAllowed()

                val restored =
                    cardRepository.restore(
                        roomId = roomId,
                        cardId = cardId,
                        expectedVersion = expectedVersion,
                        updatedAtEpochMs = now,
                    ) ?: throw BackendDomainException(
                        errorCode = ApiErrorCode.OPTIMISTIC_LOCK_CONFLICT,
                        httpStatus = 409,
                        message = "Card version conflict while restoring.",
                    )

                val seq = roomRepository.incrementAndGetSequence(roomId)
                timelineRepository.append(
                    TimelineEventRecord(
                        id = eventId,
                        roomId = roomId,
                        actorUserId = actorUserId,
                        sequenceNumber = seq,
                        eventType = EVENT_CARD_RESTORED,
                        targetEntityId = cardId,
                        encryptedPayload = restored.encryptedEnvelope,
                        occurredAtEpochMs = now,
                    ),
                )
                restored to
                    RealtimeEventEnvelope(
                        eventId = eventId,
                        roomId = roomId,
                        sequenceNumber = seq,
                        action = EVENT_CARD_RESTORED,
                        encryptedPayload = restored.encryptedEnvelope,
                        occurredAtEpochMs = now,
                    )
            }
        realtimePublisher?.publishTimelineEvent(envelope)
        return restoredCard
    }

    private suspend fun requireActiveMember(
        roomId: String,
        actorUserId: String,
    ) {
        memberRepository.findMember(roomId, actorUserId)
            ?: throw BackendDomainException(
                errorCode = ApiErrorCode.FORBIDDEN,
                httpStatus = 403,
                message = "You are not an active member of this room.",
            )
    }

    private suspend fun requireActiveMemberAndMutableRoom(
        roomId: String,
        actorUserId: String,
    ) {
        requireActiveMember(roomId, actorUserId)
        val room =
            roomRepository.findById(roomId, includeDeleted = true)
                ?: throw BackendDomainException(
                    errorCode = ApiErrorCode.NOT_FOUND,
                    httpStatus = 404,
                    message = "Room not found.",
                )
        lifecyclePolicyValidator
            .canMutateRoom(
                isImmutableRecord = room.isImmutable,
                isDeleted = room.deletedAtEpochMs != null,
            ).requireAllowed()
    }

    companion object {
        const val EVENT_CARD_CREATED: String = "CARD_CREATED"
        const val EVENT_CARD_UPDATED: String = "CARD_UPDATED"
        const val EVENT_CARD_DELETED: String = "CARD_DELETED"
        const val EVENT_CARD_RESTORED: String = "CARD_RESTORED"
    }
}
