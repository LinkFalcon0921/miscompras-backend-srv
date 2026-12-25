package com.miscompras.backend.application.services

import com.miscompras.backend.contracts.common.BackendDomainException
import com.miscompras.backend.contracts.common.ClockProvider
import com.miscompras.backend.contracts.common.IdGenerator
import com.miscompras.backend.contracts.domain.CreateSettlementCommand
import com.miscompras.backend.contracts.domain.MemberRepository
import com.miscompras.backend.contracts.domain.RoomRepository
import com.miscompras.backend.contracts.domain.SettlementRecord
import com.miscompras.backend.contracts.domain.SettlementRepository
import com.miscompras.backend.contracts.domain.SettlementService
import com.miscompras.backend.contracts.domain.TimelineEventRecord
import com.miscompras.backend.contracts.domain.TimelineRepository
import com.miscompras.backend.contracts.domain.UpdateSettlementCommand
import com.miscompras.backend.contracts.persistence.TransactionMode
import com.miscompras.backend.contracts.persistence.TransactionRunner
import com.miscompras.backend.contracts.realtime.RealtimePublisherPort
import com.miscompras.backend.contracts.validation.ZeroKnowledgeGuard
import com.miscompras.core.contracts.ApiErrorCode
import com.miscompras.core.contracts.RealtimeEventEnvelope
import com.miscompras.core.models.MemberPaymentStatus

class DefaultSettlementService(
    private val transactionRunner: TransactionRunner,
    private val settlementRepository: SettlementRepository,
    private val roomRepository: RoomRepository,
    private val memberRepository: MemberRepository,
    private val timelineRepository: TimelineRepository,
    private val zeroKnowledgeGuard: ZeroKnowledgeGuard,
    private val clockProvider: ClockProvider,
    private val idGenerator: IdGenerator,
    private val realtimePublisher: RealtimePublisherPort? = null,
) : SettlementService {
    override suspend fun createSettlement(command: CreateSettlementCommand): SettlementRecord {
        if (command.payerUserId == command.payeeUserId) {
            throw BackendDomainException(
                errorCode = ApiErrorCode.SELF_SETTLEMENT_NOT_ALLOWED,
                httpStatus = 422,
                message = "Payer and payee must be distinct room members.",
            )
        }
        zeroKnowledgeGuard.validateEnvelope(command.encryptedSummary).requireAllowed()

        val now = clockProvider.nowEpochMillis()
        val settlementId = idGenerator.nextId()
        val eventId = idGenerator.nextId()

        val (createdSettlement, envelope) =
            transactionRunner.execute(mode = TransactionMode.ReadWrite) {
                requireActiveMember(command.roomId, command.actorUserId)
                requireActiveMember(command.roomId, command.payerUserId)
                requireActiveMember(command.roomId, command.payeeUserId)

                val created =
                    settlementRepository.create(
                        SettlementRecord(
                            id = settlementId,
                            roomId = command.roomId,
                            payerUserId = command.payerUserId,
                            payeeUserId = command.payeeUserId,
                            paymentStatus = MemberPaymentStatus.PENDING,
                            encryptedSummary = command.encryptedSummary,
                            isImmutable = false,
                            createdAtEpochMs = now,
                            updatedAtEpochMs = now,
                            settledAtEpochMs = null,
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
                        eventType = EVENT_SETTLEMENT_CREATED,
                        targetEntityId = settlementId,
                        encryptedPayload = command.encryptedSummary,
                        occurredAtEpochMs = now,
                    ),
                )
                created to
                    RealtimeEventEnvelope(
                        eventId = eventId,
                        roomId = command.roomId,
                        sequenceNumber = seq,
                        action = EVENT_SETTLEMENT_CREATED,
                        encryptedPayload = command.encryptedSummary,
                        occurredAtEpochMs = now,
                    )
            }
        realtimePublisher?.publishTimelineEvent(envelope)
        return createdSettlement
    }

    override suspend fun getSettlement(
        roomId: String,
        settlementId: String,
        actorUserId: String,
    ): SettlementRecord =
        transactionRunner.execute(mode = TransactionMode.ReadOnlyReplica()) {
            requireActiveMember(roomId, actorUserId)
            settlementRepository.findById(roomId, settlementId)
                ?: throw BackendDomainException(
                    errorCode = ApiErrorCode.NOT_FOUND,
                    httpStatus = 404,
                    message = "Settlement not found.",
                )
        }

    override suspend fun listSettlements(
        roomId: String,
        actorUserId: String,
        paymentStatus: MemberPaymentStatus?,
    ): List<SettlementRecord> =
        transactionRunner.execute(mode = TransactionMode.ReadOnlyReplica()) {
            requireActiveMember(roomId, actorUserId)
            settlementRepository.listByRoom(roomId, paymentStatus)
        }

    override suspend fun updateSettlement(command: UpdateSettlementCommand): SettlementRecord {
        command.encryptedSummary?.let { zeroKnowledgeGuard.validateEnvelope(it).requireAllowed() }
        val now = clockProvider.nowEpochMillis()
        val eventId = idGenerator.nextId()

        val (updatedSettlement, envelope) =
            transactionRunner.execute(mode = TransactionMode.ReadWrite) {
                requireActiveMember(command.roomId, command.actorUserId)

                val existing =
                    settlementRepository.findById(command.roomId, command.settlementId)
                        ?: throw BackendDomainException(
                            errorCode = ApiErrorCode.NOT_FOUND,
                            httpStatus = 404,
                            message = "Settlement not found.",
                        )

                if (existing.isImmutable) {
                    throw BackendDomainException(
                        errorCode = ApiErrorCode.SETTLEMENT_IMMUTABLE_RECORD,
                        httpStatus = 409,
                        message = "Settlement is immutable and cannot be modified.",
                    )
                }

                val settledAt =
                    if (command.paymentStatus == MemberPaymentStatus.PAID && existing.settledAtEpochMs == null) {
                        now
                    } else {
                        null
                    }

                val updated =
                    settlementRepository.update(
                        roomId = command.roomId,
                        settlementId = command.settlementId,
                        expectedVersion = command.expectedVersion,
                        paymentStatus = command.paymentStatus,
                        encryptedSummary = command.encryptedSummary,
                        isImmutable = command.markImmutable,
                        settledAtEpochMs = settledAt,
                        updatedAtEpochMs = now,
                    ) ?: throw BackendDomainException(
                        errorCode = ApiErrorCode.OPTIMISTIC_LOCK_CONFLICT,
                        httpStatus = 409,
                        message = "Settlement version conflict; please refresh and retry.",
                    )

                val seq = roomRepository.incrementAndGetSequence(command.roomId)
                timelineRepository.append(
                    TimelineEventRecord(
                        id = eventId,
                        roomId = command.roomId,
                        actorUserId = command.actorUserId,
                        sequenceNumber = seq,
                        eventType = EVENT_SETTLEMENT_UPDATED,
                        targetEntityId = command.settlementId,
                        encryptedPayload = updated.encryptedSummary,
                        occurredAtEpochMs = now,
                    ),
                )
                updated to
                    RealtimeEventEnvelope(
                        eventId = eventId,
                        roomId = command.roomId,
                        sequenceNumber = seq,
                        action = EVENT_SETTLEMENT_UPDATED,
                        encryptedPayload = updated.encryptedSummary,
                        occurredAtEpochMs = now,
                    )
            }
        realtimePublisher?.publishTimelineEvent(envelope)
        return updatedSettlement
    }

    private suspend fun requireActiveMember(
        roomId: String,
        userId: String,
    ) {
        memberRepository.findMember(roomId, userId)
            ?: throw BackendDomainException(
                errorCode = ApiErrorCode.FORBIDDEN,
                httpStatus = 403,
                message = "User is not an active member of this room.",
            )
    }

    companion object {
        const val EVENT_SETTLEMENT_CREATED: String = "SETTLEMENT_CREATED"
        const val EVENT_SETTLEMENT_UPDATED: String = "SETTLEMENT_UPDATED"
    }
}
