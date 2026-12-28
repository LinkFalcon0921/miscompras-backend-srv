package com.miscompras.backend.application.services

import com.miscompras.backend.contracts.auth.AnonymousSessionTtlUpgradeHook
import com.miscompras.backend.contracts.common.BackendDomainException
import com.miscompras.backend.contracts.common.ClockProvider
import com.miscompras.backend.contracts.common.IdGenerator
import com.miscompras.backend.contracts.domain.CreateRoomCommand
import com.miscompras.backend.contracts.domain.MemberRepository
import com.miscompras.backend.contracts.domain.RoomMemberRecord
import com.miscompras.backend.contracts.domain.RoomRecord
import com.miscompras.backend.contracts.domain.RoomRepository
import com.miscompras.backend.contracts.domain.RoomService
import com.miscompras.backend.contracts.domain.TimelineEventRecord
import com.miscompras.backend.contracts.domain.TimelineRepository
import com.miscompras.backend.contracts.domain.UpdateRoomCommand
import com.miscompras.backend.contracts.persistence.TransactionMode
import com.miscompras.backend.contracts.persistence.TransactionRunner
import com.miscompras.backend.contracts.realtime.RealtimePublisherPort
import com.miscompras.backend.contracts.validation.ZeroKnowledgeGuard
import com.miscompras.core.contracts.ApiErrorCode
import com.miscompras.core.contracts.ApiLimits
import com.miscompras.core.contracts.RealtimeEventEnvelope
import com.miscompras.core.contracts.domain.LifecyclePolicyValidator
import com.miscompras.core.models.LiveOperationalRole
import com.miscompras.core.models.MemberPaymentStatus
import com.miscompras.core.models.MemberStatus
import com.miscompras.core.models.RoomPermissionRole
import com.miscompras.core.models.RoomState

class DefaultRoomService(
    private val transactionRunner: TransactionRunner,
    private val roomRepository: RoomRepository,
    private val memberRepository: MemberRepository,
    private val timelineRepository: TimelineRepository,
    private val zeroKnowledgeGuard: ZeroKnowledgeGuard,
    private val lifecyclePolicyValidator: LifecyclePolicyValidator,
    private val clockProvider: ClockProvider,
    private val idGenerator: IdGenerator,
    private val realtimePublisher: RealtimePublisherPort? = null,
    private val ttlUpgradeHook: AnonymousSessionTtlUpgradeHook? = null,
) : RoomService {
    override suspend fun createRoom(command: CreateRoomCommand): RoomRecord {
        zeroKnowledgeGuard.validateEnvelope(command.encryptedMetadata).requireAllowed()
        if (command.ownerEncryptedMemberKey.isBlank()) {
            throw BackendDomainException(
                errorCode = ApiErrorCode.VALIDATION_ERROR,
                httpStatus = 422,
                message = "Owner encrypted member key must not be blank.",
            )
        }

        val now = clockProvider.nowEpochMillis()
        val roomId = idGenerator.nextId()
        val eventId = idGenerator.nextId()

        val (createdRoom, envelope) =
            transactionRunner.execute(mode = TransactionMode.ReadWrite) {
                val created =
                    roomRepository.create(
                        RoomRecord(
                            id = roomId,
                            lifecycleMode = command.lifecycleMode,
                            ownerUserId = command.actorUserId,
                            status = RoomState.ACTIVE,
                            encryptedMetadata = command.encryptedMetadata,
                            isImmutable = false,
                            currentSequence = 1L,
                            expiresAtEpochMs = command.expiresAtEpochMs,
                            createdAtEpochMs = now,
                            updatedAtEpochMs = now,
                            version = 1L,
                        ),
                    )

                memberRepository.addMember(
                    RoomMemberRecord(
                        roomId = roomId,
                        userId = command.actorUserId,
                        permissionRole = RoomPermissionRole.OWNER,
                        operationalRole = LiveOperationalRole.BUYER,
                        paymentStatus = MemberPaymentStatus.PENDING,
                        status = MemberStatus.ACTIVE,
                        encryptedMemberKey = command.ownerEncryptedMemberKey,
                        joinedAtEpochMs = now,
                        updatedAtEpochMs = now,
                    ),
                )

                timelineRepository.append(
                    TimelineEventRecord(
                        id = eventId,
                        roomId = roomId,
                        actorUserId = command.actorUserId,
                        sequenceNumber = 1L,
                        eventType = EVENT_ROOM_CREATED,
                        targetEntityId = roomId,
                        encryptedPayload = command.encryptedMetadata,
                        occurredAtEpochMs = now,
                    ),
                )

                created to
                    RealtimeEventEnvelope(
                        eventId = eventId,
                        roomId = roomId,
                        sequenceNumber = 1L,
                        action = EVENT_ROOM_CREATED,
                        encryptedPayload = command.encryptedMetadata,
                        occurredAtEpochMs = now,
                    )
            }
        realtimePublisher?.publishTimelineEvent(envelope)
        ttlUpgradeHook?.onRoomMembershipEstablished(userId = command.actorUserId, roomId = createdRoom.id)
        return createdRoom
    }

    override suspend fun getRoom(
        roomId: String,
        actorUserId: String,
    ): RoomRecord =
        transactionRunner.execute(mode = TransactionMode.ReadOnlyReplica()) {
            memberRepository.findMember(roomId, actorUserId)
                ?: throw BackendDomainException(
                    errorCode = ApiErrorCode.FORBIDDEN,
                    httpStatus = 403,
                    message = "You are not an active member of this room.",
                )
            roomRepository.findById(roomId, includeDeleted = false)
                ?: throw BackendDomainException(
                    errorCode = ApiErrorCode.NOT_FOUND,
                    httpStatus = 404,
                    message = "Room not found.",
                )
        }

    override suspend fun listRoomsForUser(userId: String): List<RoomRecord> =
        transactionRunner.execute(mode = TransactionMode.ReadOnlyReplica()) {
            roomRepository.listByUserId(userId = userId, includeDeleted = false)
        }

    override suspend fun updateRoom(command: UpdateRoomCommand): RoomRecord {
        command.encryptedMetadata?.let { zeroKnowledgeGuard.validateEnvelope(it).requireAllowed() }
        val now = clockProvider.nowEpochMillis()
        val eventId = idGenerator.nextId()

        val (updatedRoom, envelope) =
            transactionRunner.execute(mode = TransactionMode.ReadWrite) {
                val member =
                    memberRepository.findMember(command.roomId, command.actorUserId)
                        ?: throw BackendDomainException(
                            errorCode = ApiErrorCode.FORBIDDEN,
                            httpStatus = 403,
                            message = "You are not an active member of this room.",
                        )
                if (member.permissionRole != RoomPermissionRole.OWNER && member.permissionRole != RoomPermissionRole.ADMIN) {
                    throw BackendDomainException(
                        errorCode = ApiErrorCode.FORBIDDEN_NOT_OWNER,
                        httpStatus = 403,
                        message = "Only room owners or admins can update room settings.",
                    )
                }

                val existing =
                    roomRepository.findById(command.roomId, includeDeleted = true)
                        ?: throw BackendDomainException(
                            errorCode = ApiErrorCode.NOT_FOUND,
                            httpStatus = 404,
                            message = "Room not found.",
                        )
                lifecyclePolicyValidator
                    .canMutateRoom(
                        isImmutableRecord = existing.isImmutable,
                        isDeleted = existing.deletedAtEpochMs != null,
                    ).requireAllowed()

                val updated =
                    roomRepository.update(
                        roomId = command.roomId,
                        expectedVersion = command.expectedVersion,
                        status = command.newStatus,
                        encryptedMetadata = command.encryptedMetadata,
                        isImmutable = command.isImmutable,
                        updatedAtEpochMs = now,
                    ) ?: throw BackendDomainException(
                        errorCode = ApiErrorCode.OPTIMISTIC_LOCK_CONFLICT,
                        httpStatus = 409,
                        message = "Room version conflict; please refresh and retry.",
                    )

                val seq = roomRepository.incrementAndGetSequence(command.roomId)
                timelineRepository.append(
                    TimelineEventRecord(
                        id = eventId,
                        roomId = command.roomId,
                        actorUserId = command.actorUserId,
                        sequenceNumber = seq,
                        eventType = EVENT_ROOM_UPDATED,
                        targetEntityId = command.roomId,
                        encryptedPayload = updated.encryptedMetadata,
                        occurredAtEpochMs = now,
                    ),
                )
                updated.copy(currentSequence = seq) to
                    RealtimeEventEnvelope(
                        eventId = eventId,
                        roomId = command.roomId,
                        sequenceNumber = seq,
                        action = EVENT_ROOM_UPDATED,
                        encryptedPayload = updated.encryptedMetadata,
                        occurredAtEpochMs = now,
                    )
            }
        realtimePublisher?.publishTimelineEvent(envelope)
        return updatedRoom
    }

    override suspend fun softDeleteRoom(
        roomId: String,
        actorUserId: String,
        expectedVersion: Long,
    ): RoomRecord {
        val now = clockProvider.nowEpochMillis()
        val cooldownUntil = now + ApiLimits.RESTORE_COOLDOWN_MAX_MS
        val eventId = idGenerator.nextId()

        val (deletedRoom, envelope) =
            transactionRunner.execute(mode = TransactionMode.ReadWrite) {
                val member =
                    memberRepository.findMember(roomId, actorUserId)
                        ?: throw BackendDomainException(
                            errorCode = ApiErrorCode.FORBIDDEN,
                            httpStatus = 403,
                            message = "You are not an active member of this room.",
                        )
                if (member.permissionRole != RoomPermissionRole.OWNER) {
                    throw BackendDomainException(
                        errorCode = ApiErrorCode.FORBIDDEN_NOT_OWNER,
                        httpStatus = 403,
                        message = "Only the room owner can delete the room.",
                    )
                }

                val existing =
                    roomRepository.findById(roomId, includeDeleted = true)
                        ?: throw BackendDomainException(
                            errorCode = ApiErrorCode.NOT_FOUND,
                            httpStatus = 404,
                            message = "Room not found.",
                        )
                lifecyclePolicyValidator
                    .canMutateRoom(
                        isImmutableRecord = existing.isImmutable,
                        isDeleted = existing.deletedAtEpochMs != null,
                    ).requireAllowed()

                val deleted =
                    roomRepository.softDelete(
                        roomId = roomId,
                        expectedVersion = expectedVersion,
                        deletedAtEpochMs = now,
                        restoreCooldownUntilEpochMs = cooldownUntil,
                    ) ?: throw BackendDomainException(
                        errorCode = ApiErrorCode.OPTIMISTIC_LOCK_CONFLICT,
                        httpStatus = 409,
                        message = "Room version conflict while deleting.",
                    )

                val seq = roomRepository.incrementAndGetSequence(roomId)
                timelineRepository.append(
                    TimelineEventRecord(
                        id = eventId,
                        roomId = roomId,
                        actorUserId = actorUserId,
                        sequenceNumber = seq,
                        eventType = EVENT_ROOM_DELETED,
                        targetEntityId = roomId,
                        encryptedPayload = deleted.encryptedMetadata,
                        occurredAtEpochMs = now,
                    ),
                )
                deleted.copy(currentSequence = seq) to
                    RealtimeEventEnvelope(
                        eventId = eventId,
                        roomId = roomId,
                        sequenceNumber = seq,
                        action = EVENT_ROOM_DELETED,
                        encryptedPayload = deleted.encryptedMetadata,
                        occurredAtEpochMs = now,
                    )
            }
        realtimePublisher?.publishTimelineEvent(envelope)
        realtimePublisher?.publishRoomDeleted(roomId = roomId, occurredAtEpochMs = now)
        return deletedRoom
    }

    override suspend fun restoreRoom(
        roomId: String,
        actorUserId: String,
        expectedVersion: Long,
    ): RoomRecord {
        val now = clockProvider.nowEpochMillis()
        val eventId = idGenerator.nextId()

        val (restoredRoom, envelope) =
            transactionRunner.execute(mode = TransactionMode.ReadWrite) {
                val member =
                    memberRepository.findMember(roomId, actorUserId)
                        ?: throw BackendDomainException(
                            errorCode = ApiErrorCode.FORBIDDEN,
                            httpStatus = 403,
                            message = "You are not an active member of this room.",
                        )
                if (member.permissionRole != RoomPermissionRole.OWNER) {
                    throw BackendDomainException(
                        errorCode = ApiErrorCode.FORBIDDEN_NOT_OWNER,
                        httpStatus = 403,
                        message = "Only the room owner can restore the room.",
                    )
                }

                val existing =
                    roomRepository.findById(roomId, includeDeleted = true)
                        ?: throw BackendDomainException(
                            errorCode = ApiErrorCode.NOT_FOUND,
                            httpStatus = 404,
                            message = "Room not found.",
                        )
                lifecyclePolicyValidator
                    .canRestore(
                        isDeleted = existing.deletedAtEpochMs != null,
                        restoreCooldownUntilEpochMs = existing.restoreCooldownUntilEpochMs,
                        nowEpochMs = now,
                    ).requireAllowed()

                val restored =
                    roomRepository.restore(
                        roomId = roomId,
                        expectedVersion = expectedVersion,
                        updatedAtEpochMs = now,
                    ) ?: throw BackendDomainException(
                        errorCode = ApiErrorCode.OPTIMISTIC_LOCK_CONFLICT,
                        httpStatus = 409,
                        message = "Room version conflict while restoring.",
                    )

                val seq = roomRepository.incrementAndGetSequence(roomId)
                timelineRepository.append(
                    TimelineEventRecord(
                        id = eventId,
                        roomId = roomId,
                        actorUserId = actorUserId,
                        sequenceNumber = seq,
                        eventType = EVENT_ROOM_RESTORED,
                        targetEntityId = roomId,
                        encryptedPayload = restored.encryptedMetadata,
                        occurredAtEpochMs = now,
                    ),
                )
                restored.copy(currentSequence = seq) to
                    RealtimeEventEnvelope(
                        eventId = eventId,
                        roomId = roomId,
                        sequenceNumber = seq,
                        action = EVENT_ROOM_RESTORED,
                        encryptedPayload = restored.encryptedMetadata,
                        occurredAtEpochMs = now,
                    )
            }
        realtimePublisher?.publishTimelineEvent(envelope)
        return restoredRoom
    }

    companion object {
        const val EVENT_ROOM_CREATED: String = "ROOM_CREATED"
        const val EVENT_ROOM_UPDATED: String = "ROOM_UPDATED"
        const val EVENT_ROOM_DELETED: String = "ROOM_DELETED"
        const val EVENT_ROOM_RESTORED: String = "ROOM_RESTORED"
    }
}
