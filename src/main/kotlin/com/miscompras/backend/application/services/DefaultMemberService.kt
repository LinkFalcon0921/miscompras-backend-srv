package com.miscompras.backend.application.services

import com.miscompras.backend.contracts.common.BackendDomainException
import com.miscompras.backend.contracts.common.ClockProvider
import com.miscompras.backend.contracts.domain.MemberRepository
import com.miscompras.backend.contracts.domain.MemberService
import com.miscompras.backend.contracts.domain.RoomMemberRecord
import com.miscompras.backend.contracts.persistence.TransactionMode
import com.miscompras.backend.contracts.persistence.TransactionRunner
import com.miscompras.backend.contracts.realtime.RealtimePublisherPort
import com.miscompras.core.contracts.ApiErrorCode
import com.miscompras.core.models.LiveOperationalRole
import com.miscompras.core.models.MemberPaymentStatus
import com.miscompras.core.models.RoomPermissionRole

class DefaultMemberService(
    private val transactionRunner: TransactionRunner,
    private val memberRepository: MemberRepository,
    private val clockProvider: ClockProvider,
    private val realtimePublisher: RealtimePublisherPort? = null,
) : MemberService {
    override suspend fun listActiveMembers(
        roomId: String,
        actorUserId: String,
    ): List<RoomMemberRecord> =
        transactionRunner.execute(mode = TransactionMode.ReadOnlyReplica()) {
            memberRepository.findMember(roomId, actorUserId)
                ?: throw BackendDomainException(
                    errorCode = ApiErrorCode.FORBIDDEN,
                    httpStatus = 403,
                    message = "You are not an active member of this room.",
                )
            memberRepository.listActiveMembers(roomId)
        }

    override suspend fun updateMemberRoles(
        roomId: String,
        actorUserId: String,
        targetUserId: String,
        permissionRole: RoomPermissionRole?,
        operationalRole: LiveOperationalRole?,
    ): RoomMemberRecord {
        val now = clockProvider.nowEpochMillis()
        return transactionRunner.execute(mode = TransactionMode.ReadWrite) {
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
                    message = "Insufficient permissions to update member roles.",
                )
            }

            val target =
                memberRepository.findMember(roomId, targetUserId)
                    ?: throw BackendDomainException(
                        errorCode = ApiErrorCode.NOT_FOUND,
                        httpStatus = 404,
                        message = "Target room member not found.",
                    )

            if (target.permissionRole == RoomPermissionRole.OWNER && permissionRole != null && permissionRole != RoomPermissionRole.OWNER) {
                val activeOwners = memberRepository.listActiveMembers(roomId).count { it.permissionRole == RoomPermissionRole.OWNER }
                if (activeOwners <= 1) {
                    throw BackendDomainException(
                        errorCode = ApiErrorCode.ACCOUNT_DELETION_REQUIRES_OWNERSHIP_TRANSFER,
                        httpStatus = 409,
                        message = "Room must retain at least one active OWNER.",
                    )
                }
            }

            memberRepository.updateRoles(
                roomId = roomId,
                userId = targetUserId,
                permissionRole = permissionRole,
                operationalRole = operationalRole,
                updatedAtEpochMs = now,
            ) ?: throw BackendDomainException(
                errorCode = ApiErrorCode.NOT_FOUND,
                httpStatus = 404,
                message = "Target room member not found.",
            )
        }
    }

    override suspend fun updateMemberPayment(
        roomId: String,
        actorUserId: String,
        targetUserId: String,
        paymentStatus: MemberPaymentStatus,
        paymentProofBlobId: String?,
    ): RoomMemberRecord {
        val now = clockProvider.nowEpochMillis()
        return transactionRunner.execute(mode = TransactionMode.ReadWrite) {
            val actor =
                memberRepository.findMember(roomId, actorUserId)
                    ?: throw BackendDomainException(
                        errorCode = ApiErrorCode.FORBIDDEN,
                        httpStatus = 403,
                        message = "You are not an active member of this room.",
                    )
            val isSelf = actorUserId == targetUserId
            val isPrivileged =
                actor.permissionRole == RoomPermissionRole.OWNER || actor.permissionRole == RoomPermissionRole.ADMIN
            if (!isSelf && !isPrivileged) {
                throw BackendDomainException(
                    errorCode = ApiErrorCode.FORBIDDEN,
                    httpStatus = 403,
                    message = "You do not have permission to update another member's payment status.",
                )
            }

            memberRepository.updatePayment(
                roomId = roomId,
                userId = targetUserId,
                paymentStatus = paymentStatus,
                paymentProofBlobId = paymentProofBlobId,
                updatedAtEpochMs = now,
            ) ?: throw BackendDomainException(
                errorCode = ApiErrorCode.NOT_FOUND,
                httpStatus = 404,
                message = "Target room member not found.",
            )
        }
    }

    override suspend fun removeOrLeaveMember(
        roomId: String,
        actorUserId: String,
        targetUserId: String,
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
            val isSelf = actorUserId == targetUserId
            val isPrivileged =
                actor.permissionRole == RoomPermissionRole.OWNER || actor.permissionRole == RoomPermissionRole.ADMIN
            if (!isSelf && !isPrivileged) {
                throw BackendDomainException(
                    errorCode = ApiErrorCode.FORBIDDEN,
                    httpStatus = 403,
                    message = "Insufficient permissions to remove another member.",
                )
            }

            val target =
                memberRepository.findMember(roomId, targetUserId)
                    ?: throw BackendDomainException(
                        errorCode = ApiErrorCode.NOT_FOUND,
                        httpStatus = 404,
                        message = "Target room member not found.",
                    )

            if (target.permissionRole == RoomPermissionRole.OWNER) {
                val activeOwners = memberRepository.listActiveMembers(roomId).count { it.permissionRole == RoomPermissionRole.OWNER }
                if (activeOwners <= 1) {
                    throw BackendDomainException(
                        errorCode = ApiErrorCode.ACCOUNT_DELETION_REQUIRES_OWNERSHIP_TRANSFER,
                        httpStatus = 409,
                        message = "Cannot remove the last active OWNER of the room.",
                    )
                }
            }

            val removed = memberRepository.softRemoveMember(roomId, targetUserId, now)
            if (!removed) {
                throw BackendDomainException(
                    errorCode = ApiErrorCode.NOT_FOUND,
                    httpStatus = 404,
                    message = "Target room member not found.",
                )
            }
        }
        realtimePublisher?.publishMemberRevoked(
            roomId = roomId,
            revokedUserId = targetUserId,
            occurredAtEpochMs = now,
        )
    }
}
