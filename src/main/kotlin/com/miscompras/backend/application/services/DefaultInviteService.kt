package com.miscompras.backend.application.services

import com.miscompras.backend.contracts.auth.AnonymousSessionTtlUpgradeHook
import com.miscompras.backend.contracts.common.BackendDomainException
import com.miscompras.backend.contracts.common.ClockProvider
import com.miscompras.backend.contracts.common.IdGenerator
import com.miscompras.backend.contracts.domain.CreateInviteCommand
import com.miscompras.backend.contracts.domain.CreatedInviteResult
import com.miscompras.backend.contracts.domain.InviteRepository
import com.miscompras.backend.contracts.domain.InviteService
import com.miscompras.backend.contracts.domain.MemberRepository
import com.miscompras.backend.contracts.domain.RedeemInviteCommand
import com.miscompras.backend.contracts.domain.RedeemedInviteResult
import com.miscompras.backend.contracts.domain.RoomInviteRecord
import com.miscompras.backend.contracts.domain.RoomMemberRecord
import com.miscompras.backend.contracts.domain.RoomRepository
import com.miscompras.backend.contracts.domain.TimelineEventRecord
import com.miscompras.backend.contracts.domain.TimelineRepository
import com.miscompras.backend.contracts.persistence.TransactionMode
import com.miscompras.backend.contracts.persistence.TransactionRunner
import com.miscompras.backend.contracts.realtime.RealtimePublisherPort
import com.miscompras.backend.contracts.validation.ZeroKnowledgeGuard
import com.miscompras.core.contracts.ApiErrorCode
import com.miscompras.core.contracts.RealtimeEventEnvelope
import com.miscompras.core.models.LiveOperationalRole
import com.miscompras.core.models.MemberPaymentStatus
import com.miscompras.core.models.MemberStatus
import com.miscompras.core.models.RoomPermissionRole
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

class DefaultInviteService(
    private val transactionRunner: TransactionRunner,
    private val inviteRepository: InviteRepository,
    private val memberRepository: MemberRepository,
    private val roomRepository: RoomRepository,
    private val timelineRepository: TimelineRepository,
    private val zeroKnowledgeGuard: ZeroKnowledgeGuard,
    private val clockProvider: ClockProvider,
    private val idGenerator: IdGenerator,
    private val secureRandom: SecureRandom = SecureRandom(),
    private val realtimePublisher: RealtimePublisherPort? = null,
    private val ttlUpgradeHook: AnonymousSessionTtlUpgradeHook? = null,
) : InviteService {
    override suspend fun createInvite(command: CreateInviteCommand): CreatedInviteResult {
        if (command.maxUses <= 0 || command.ttlSeconds <= 0L) {
            throw BackendDomainException(
                errorCode = ApiErrorCode.VALIDATION_ERROR,
                httpStatus = 422,
                message = "Invite maxUses and ttlSeconds must be strictly positive.",
            )
        }

        val now = clockProvider.nowEpochMillis()
        val expiresAt = now + (command.ttlSeconds * MILLIS_PER_SECOND)
        val inviteId = idGenerator.nextId()
        val rawToken = generateRawToken()
        val tokenHash = sha256Hex(rawToken)

        val created =
            transactionRunner.execute(mode = TransactionMode.ReadWrite) {
                val actor =
                    memberRepository.findMember(command.roomId, command.actorUserId)
                        ?: throw BackendDomainException(
                            errorCode = ApiErrorCode.FORBIDDEN,
                            httpStatus = 403,
                            message = "You are not an active member of this room.",
                        )
                if (actor.permissionRole != RoomPermissionRole.OWNER && actor.permissionRole != RoomPermissionRole.ADMIN) {
                    throw BackendDomainException(
                        errorCode = ApiErrorCode.FORBIDDEN_NOT_OWNER,
                        httpStatus = 403,
                        message = "Only room owners or admins can create invites.",
                    )
                }

                inviteRepository.create(
                    RoomInviteRecord(
                        id = inviteId,
                        roomId = command.roomId,
                        createdByUserId = command.actorUserId,
                        tokenHash = tokenHash,
                        maxUses = command.maxUses,
                        currentUses = 0,
                        expiresAtEpochMs = expiresAt,
                        revokedAtEpochMs = null,
                        createdAtEpochMs = now,
                    ),
                )
            }

        return CreatedInviteResult(invite = created, rawToken = rawToken)
    }

    override suspend fun listInvites(
        roomId: String,
        actorUserId: String,
    ): List<RoomInviteRecord> =
        transactionRunner.execute(mode = TransactionMode.ReadOnlyReplica()) {
            memberRepository.findMember(roomId, actorUserId)
                ?: throw BackendDomainException(
                    errorCode = ApiErrorCode.FORBIDDEN,
                    httpStatus = 403,
                    message = "You are not an active member of this room.",
                )
            inviteRepository.listByRoom(roomId)
        }

    override suspend fun revokeInvite(
        roomId: String,
        inviteId: String,
        actorUserId: String,
    ) {
        val now = clockProvider.nowEpochMillis()
        transactionRunner.execute(mode = TransactionMode.ReadWrite) {
            val actor =
                memberRepository.findMember(roomId, actorUserId)
                    ?: throw BackendDomainException(
                        errorCode = ApiErrorCode.FORBIDDEN,
                        httpStatus = 403,
                        message = "You are not an active member of this room.",
                    )
            if (actor.permissionRole != RoomPermissionRole.OWNER && actor.permissionRole != RoomPermissionRole.ADMIN) {
                throw BackendDomainException(
                    errorCode = ApiErrorCode.FORBIDDEN_NOT_OWNER,
                    httpStatus = 403,
                    message = "Only room owners or admins can revoke invites.",
                )
            }

            val invite = inviteRepository.findById(inviteId)
            if (invite == null || invite.roomId != roomId) {
                throw BackendDomainException(
                    errorCode = ApiErrorCode.NOT_FOUND,
                    httpStatus = 404,
                    message = "Invite not found.",
                )
            }
            inviteRepository.revoke(inviteId, now)
        }
    }

    override suspend fun redeemInvite(command: RedeemInviteCommand): RedeemedInviteResult {
        if (command.rawToken.isBlank() || command.encryptedMemberKey.isBlank()) {
            throw BackendDomainException(
                errorCode = ApiErrorCode.VALIDATION_ERROR,
                httpStatus = 422,
                message = "Invite token and encrypted member key are required.",
            )
        }
        zeroKnowledgeGuard.validateEnvelope(command.timelineEventPayload).requireAllowed()

        val now = clockProvider.nowEpochMillis()
        val tokenHash = sha256Hex(command.rawToken)
        val eventId = idGenerator.nextId()

        val (redeemedResult, envelope) =
            transactionRunner.execute(mode = TransactionMode.ReadWrite) {
                val invite =
                    inviteRepository.findByTokenHash(tokenHash)
                        ?: throw BackendDomainException(
                            errorCode = ApiErrorCode.INVITE_EXPIRED_OR_REVOKED,
                            httpStatus = 409,
                            message = "Invite token is invalid, expired, or revoked.",
                        )

                val updatedInvite =
                    inviteRepository.incrementUsageIfAvailable(invite.id, now)
                        ?: throw BackendDomainException(
                            errorCode = ApiErrorCode.INVITE_EXPIRED_OR_REVOKED,
                            httpStatus = 409,
                            message = "Invite token has expired, been revoked, or reached max uses.",
                        )

                val existingMember = memberRepository.findMember(invite.roomId, command.actorUserId, includeDeleted = false)
                if (existingMember != null) {
                    throw BackendDomainException(
                        errorCode = ApiErrorCode.ALREADY_ROOM_MEMBER,
                        httpStatus = 409,
                        message = "User is already an active member of this room.",
                    )
                }

                val member =
                    memberRepository.addMember(
                        RoomMemberRecord(
                            roomId = invite.roomId,
                            userId = command.actorUserId,
                            permissionRole = RoomPermissionRole.MEMBER,
                            operationalRole = LiveOperationalRole.CONSULTANT,
                            paymentStatus = MemberPaymentStatus.PENDING,
                            status = MemberStatus.ACTIVE,
                            encryptedMemberKey = command.encryptedMemberKey,
                            joinedAtEpochMs = now,
                            updatedAtEpochMs = now,
                        ),
                    )

                val seq = roomRepository.incrementAndGetSequence(invite.roomId)
                timelineRepository.append(
                    TimelineEventRecord(
                        id = eventId,
                        roomId = invite.roomId,
                        actorUserId = command.actorUserId,
                        sequenceNumber = seq,
                        eventType = EVENT_MEMBER_JOINED,
                        targetEntityId = command.actorUserId,
                        encryptedPayload = command.timelineEventPayload,
                        occurredAtEpochMs = now,
                    ),
                )

                RedeemedInviteResult(invite = updatedInvite, member = member) to
                    RealtimeEventEnvelope(
                        eventId = eventId,
                        roomId = invite.roomId,
                        sequenceNumber = seq,
                        action = EVENT_MEMBER_JOINED,
                        encryptedPayload = command.timelineEventPayload,
                        occurredAtEpochMs = now,
                    )
            }
        realtimePublisher?.publishTimelineEvent(envelope)
        ttlUpgradeHook?.onRoomMembershipEstablished(userId = command.actorUserId, roomId = redeemedResult.invite.roomId)
        return redeemedResult
    }

    private fun generateRawToken(): String {
        val bytes = ByteArray(RAW_TOKEN_BYTES)
        secureRandom.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    companion object {
        const val EVENT_MEMBER_JOINED: String = "MEMBER_JOINED"
        private const val RAW_TOKEN_BYTES: Int = 32
        private const val MILLIS_PER_SECOND: Long = 1_000L

        internal fun sha256Hex(rawToken: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(rawToken.encodeToByteArray())
            return digest.joinToString(separator = "") { byte -> "%02x".format(byte) }
        }
    }
}
