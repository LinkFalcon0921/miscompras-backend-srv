package com.miscompras.backend.contracts.domain

import com.miscompras.backend.contracts.config.PaginationLimitsConfig
import com.miscompras.core.contracts.SequencePageRequest
import com.miscompras.core.contracts.SequencePageResult
import com.miscompras.core.models.EncryptedEnvelope
import com.miscompras.core.models.LiveOperationalRole
import com.miscompras.core.models.MemberPaymentStatus
import com.miscompras.core.models.RoomLifecycleMode
import com.miscompras.core.models.RoomPermissionRole
import com.miscompras.core.models.RoomState

/** Command to create a new Zero-Knowledge room atomically with its `OWNER` membership and initial timeline event. */
data class CreateRoomCommand(
    val actorUserId: String,
    val lifecycleMode: RoomLifecycleMode,
    val encryptedMetadata: EncryptedEnvelope,
    val ownerEncryptedMemberKey: String,
    val expiresAtEpochMs: Long? = null,
)

/** Command to update room status or encrypted metadata under optimistic locking. */
data class UpdateRoomCommand(
    val roomId: String,
    val actorUserId: String,
    val expectedVersion: Long,
    val newStatus: RoomState? = null,
    val encryptedMetadata: EncryptedEnvelope? = null,
    val isImmutable: Boolean? = null,
)

/** Command to issue a room invitation; raw token is returned once and never persisted. */
data class CreateInviteCommand(
    val roomId: String,
    val actorUserId: String,
    val maxUses: Int = 1,
    val ttlSeconds: Long = DEFAULT_TTL_SECONDS,
) {
    companion object {
        const val DEFAULT_TTL_SECONDS: Long = 86_400L
    }
}

/** One-time result returned on invite creation exposing [rawToken] once while persisting only `tokenHash`. */
data class CreatedInviteResult(
    val invite: RoomInviteRecord,
    val rawToken: String,
)

/** Command to redeem an invite using its plaintext token (hashed via SHA-256 before lookup). */
data class RedeemInviteCommand(
    val rawToken: String,
    val actorUserId: String,
    val encryptedMemberKey: String,
    val timelineEventPayload: EncryptedEnvelope,
)

/** Result of atomically redeeming an invite and adding the caller as a room member. */
data class RedeemedInviteResult(
    val invite: RoomInviteRecord,
    val member: RoomMemberRecord,
)

/** Command to create an encrypted card and append its timeline event atomically. */
data class CreateCardCommand(
    val roomId: String,
    val actorUserId: String,
    val encryptedEnvelope: EncryptedEnvelope,
)

/** Command to update an encrypted card with optimistic locking and `CONFLICT_DELETE_WINS` protection. */
data class UpdateCardCommand(
    val roomId: String,
    val cardId: String,
    val actorUserId: String,
    val expectedVersion: Long,
    val encryptedEnvelope: EncryptedEnvelope,
)

/** Command to create a Zero-Knowledge settlement between two distinct active room members. */
data class CreateSettlementCommand(
    val roomId: String,
    val actorUserId: String,
    val payerUserId: String,
    val payeeUserId: String,
    val encryptedSummary: EncryptedEnvelope,
)

/** Command to update settlement payment status or encrypted summary under optimistic locking and immutability checks. */
data class UpdateSettlementCommand(
    val roomId: String,
    val settlementId: String,
    val actorUserId: String,
    val expectedVersion: Long,
    val paymentStatus: MemberPaymentStatus? = null,
    val encryptedSummary: EncryptedEnvelope? = null,
    val markImmutable: Boolean? = null,
)

/**
 * Point-in-time consistent Zero-Knowledge snapshot aggregate returned by [RoomSnapshotService].
 */
data class RoomSnapshotResult(
    val room: RoomRecord,
    val members: List<RoomMemberRecord>,
    val cards: List<CardRecord>,
    val settlements: List<SettlementRecord>,
    val snapshotSequence: Long,
    val serverTimeEpochMs: Long,
) {
    init {
        require(snapshotSequence >= room.currentSequence) {
            "snapshotSequence ($snapshotSequence) must be >= room.currentSequence (${room.currentSequence})"
        }
        require(serverTimeEpochMs >= 0L) { "serverTimeEpochMs must be >= 0" }
    }
}

/**
 * Thin read-only coordinator port assembling a consistent room snapshot inside a single
 * `REPEATABLE_READ` transaction over the existing repositories without composing multiple services.
 */
interface RoomSnapshotService {
    suspend fun getSnapshot(
        roomId: String,
        actorUserId: String,
        includeDeleted: Boolean = false,
    ): RoomSnapshotResult
}

/** Domain service port for collaborative room lifecycle operations. */
interface RoomService {
    suspend fun createRoom(command: CreateRoomCommand): RoomRecord

    suspend fun getRoom(
        roomId: String,
        actorUserId: String,
    ): RoomRecord

    suspend fun listRoomsForUser(userId: String): List<RoomRecord>

    suspend fun updateRoom(command: UpdateRoomCommand): RoomRecord

    suspend fun softDeleteRoom(
        roomId: String,
        actorUserId: String,
        expectedVersion: Long,
    ): RoomRecord

    suspend fun restoreRoom(
        roomId: String,
        actorUserId: String,
        expectedVersion: Long,
    ): RoomRecord
}

/** Domain service port for room membership, role management, and payment proof updates. */
interface MemberService {
    suspend fun listActiveMembers(
        roomId: String,
        actorUserId: String,
    ): List<RoomMemberRecord>

    suspend fun updateMemberRoles(
        roomId: String,
        actorUserId: String,
        targetUserId: String,
        permissionRole: RoomPermissionRole? = null,
        operationalRole: LiveOperationalRole? = null,
    ): RoomMemberRecord

    suspend fun updateMemberPayment(
        roomId: String,
        actorUserId: String,
        targetUserId: String,
        paymentStatus: MemberPaymentStatus,
        paymentProofBlobId: String? = null,
    ): RoomMemberRecord

    suspend fun removeOrLeaveMember(
        roomId: String,
        actorUserId: String,
        targetUserId: String,
    )
}

/** Domain service port for Zero-Knowledge room invitations (SHA-256 hashed tokens). */
interface InviteService {
    suspend fun createInvite(command: CreateInviteCommand): CreatedInviteResult

    suspend fun listInvites(
        roomId: String,
        actorUserId: String,
    ): List<RoomInviteRecord>

    suspend fun revokeInvite(
        roomId: String,
        inviteId: String,
        actorUserId: String,
    )

    suspend fun redeemInvite(command: RedeemInviteCommand): RedeemedInviteResult
}

/** Domain service port for encrypted shopping cards with optimistic locking and soft-delete cooldowns. */
interface CardService {
    suspend fun createCard(command: CreateCardCommand): CardRecord

    suspend fun getCard(
        roomId: String,
        cardId: String,
        actorUserId: String,
    ): CardRecord

    suspend fun listCards(
        roomId: String,
        actorUserId: String,
        includeDeleted: Boolean = false,
    ): List<CardRecord>

    suspend fun updateCard(command: UpdateCardCommand): CardRecord

    suspend fun softDeleteCard(
        roomId: String,
        cardId: String,
        actorUserId: String,
        expectedVersion: Long,
    ): CardRecord

    suspend fun restoreCard(
        roomId: String,
        cardId: String,
        actorUserId: String,
        expectedVersion: Long,
    ): CardRecord
}

/** Domain service port for read-only cursor-paginated room timeline queries. */
interface TimelineService {
    suspend fun listTimeline(
        roomId: String,
        actorUserId: String,
        page: SequencePageRequest,
        limits: PaginationLimitsConfig = PaginationLimitsConfig(),
    ): SequencePageResult<TimelineEventRecord>

    suspend fun getLatestSequence(
        roomId: String,
        actorUserId: String,
    ): Long
}

/** Domain service port for checkout settlements with immutability and optimistic locking guards. */
interface SettlementService {
    suspend fun createSettlement(command: CreateSettlementCommand): SettlementRecord

    suspend fun getSettlement(
        roomId: String,
        settlementId: String,
        actorUserId: String,
    ): SettlementRecord

    suspend fun listSettlements(
        roomId: String,
        actorUserId: String,
        paymentStatus: MemberPaymentStatus? = null,
    ): List<SettlementRecord>

    suspend fun updateSettlement(command: UpdateSettlementCommand): SettlementRecord
}
