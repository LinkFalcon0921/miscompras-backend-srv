package com.miscompras.backend.contracts.domain

import com.miscompras.backend.contracts.config.PaginationLimitsConfig
import com.miscompras.core.contracts.SequencePageRequest
import com.miscompras.core.contracts.SequencePageResult
import com.miscompras.core.models.EncryptedEnvelope
import com.miscompras.core.models.LiveOperationalRole
import com.miscompras.core.models.MemberPaymentStatus
import com.miscompras.core.models.MemberStatus
import com.miscompras.core.models.RoomLifecycleMode
import com.miscompras.core.models.RoomPermissionRole
import com.miscompras.core.models.RoomState

/**
 * Helper enforcing per-environment [PaginationLimitsConfig.maxPageSize] on incoming
 * [SequencePageRequest] instances before hitting any repository implementation.
 */
fun SequencePageRequest.requireWithin(limits: PaginationLimitsConfig): SequencePageRequest {
    require(limit <= limits.maxPageSize) {
        "Requested page limit ($limit) exceeds active environment maxPageSize (${limits.maxPageSize})."
    }
    return this
}

/** Pure persistence record aligned 1:1 with `rooms` (`V2__init_domain_schema.sql`). */
data class RoomRecord(
    val id: String,
    val lifecycleMode: RoomLifecycleMode,
    val ownerUserId: String,
    val status: RoomState,
    val encryptedMetadata: EncryptedEnvelope,
    val isImmutable: Boolean = false,
    val currentSequence: Long = 0L,
    val expiresAtEpochMs: Long? = null,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
    val deletedAtEpochMs: Long? = null,
    val restoreCooldownUntilEpochMs: Long? = null,
    val version: Long = 1L,
)

/** Pure persistence record aligned 1:1 with `room_members` (`V2__init_domain_schema.sql`). */
data class RoomMemberRecord(
    val roomId: String,
    val userId: String,
    val permissionRole: RoomPermissionRole,
    val operationalRole: LiveOperationalRole,
    val paymentStatus: MemberPaymentStatus,
    val paymentProofBlobId: String? = null,
    val status: MemberStatus = MemberStatus.ACTIVE,
    val encryptedMemberKey: String,
    val joinedAtEpochMs: Long,
    val updatedAtEpochMs: Long,
    val deletedAtEpochMs: Long? = null,
)

/** Pure persistence record aligned 1:1 with `room_invites` (`V2__init_domain_schema.sql`). */
data class RoomInviteRecord(
    val id: String,
    val roomId: String,
    val createdByUserId: String,
    val tokenHash: String,
    val maxUses: Int,
    val currentUses: Int = 0,
    val expiresAtEpochMs: Long,
    val revokedAtEpochMs: Long? = null,
    val createdAtEpochMs: Long,
)

/** Pure persistence record aligned 1:1 with `cards` (`V2__init_domain_schema.sql`). */
data class CardRecord(
    val id: String,
    val roomId: String,
    val createdByUserId: String,
    val encryptedEnvelope: EncryptedEnvelope,
    val envelopeByteSize: Int = encryptedEnvelope.byteLength,
    val schemaVersion: Int = encryptedEnvelope.schemaVersion,
    val isImmutable: Boolean = false,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
    val deletedAtEpochMs: Long? = null,
    val restoreCooldownUntilEpochMs: Long? = null,
    val version: Long = 1L,
)

/** Pure persistence record aligned 1:1 with `timeline_events` (`V2__init_domain_schema.sql`). */
data class TimelineEventRecord(
    val id: String,
    val roomId: String,
    val actorUserId: String,
    val sequenceNumber: Long,
    val eventType: String,
    val targetEntityId: String? = null,
    val encryptedPayload: EncryptedEnvelope,
    val occurredAtEpochMs: Long,
)

/** Pure persistence record aligned 1:1 with `settlements` (`V2__init_domain_schema.sql`). */
data class SettlementRecord(
    val id: String,
    val roomId: String,
    val payerUserId: String,
    val payeeUserId: String,
    val paymentStatus: MemberPaymentStatus,
    val encryptedSummary: EncryptedEnvelope,
    val isImmutable: Boolean = false,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
    val settledAtEpochMs: Long? = null,
    val version: Long = 1L,
)

/**
 * Zero-Knowledge persistence port for collaborative shopping rooms.
 */
interface RoomRepository {
    fun create(room: RoomRecord): RoomRecord

    fun findById(
        roomId: String,
        includeDeleted: Boolean = false,
    ): RoomRecord?

    fun listByUserId(
        userId: String,
        includeDeleted: Boolean = false,
    ): List<RoomRecord>

    fun update(
        roomId: String,
        expectedVersion: Long,
        status: RoomState? = null,
        encryptedMetadata: EncryptedEnvelope? = null,
        isImmutable: Boolean? = null,
        updatedAtEpochMs: Long,
    ): RoomRecord?

    fun softDelete(
        roomId: String,
        expectedVersion: Long,
        deletedAtEpochMs: Long,
        restoreCooldownUntilEpochMs: Long,
    ): RoomRecord?

    fun restore(
        roomId: String,
        expectedVersion: Long,
        updatedAtEpochMs: Long,
    ): RoomRecord?

    fun incrementAndGetSequence(roomId: String): Long
}

/**
 * Persistence port for room memberships, permission/operational roles, and payment status.
 */
interface MemberRepository {
    fun addMember(member: RoomMemberRecord): RoomMemberRecord

    fun findMember(
        roomId: String,
        userId: String,
        includeDeleted: Boolean = false,
    ): RoomMemberRecord?

    fun listActiveMembers(roomId: String): List<RoomMemberRecord>

    fun updateRoles(
        roomId: String,
        userId: String,
        permissionRole: RoomPermissionRole? = null,
        operationalRole: LiveOperationalRole? = null,
        updatedAtEpochMs: Long,
    ): RoomMemberRecord?

    fun updatePayment(
        roomId: String,
        userId: String,
        paymentStatus: MemberPaymentStatus,
        paymentProofBlobId: String? = null,
        updatedAtEpochMs: Long,
    ): RoomMemberRecord?

    fun updateMemberSecurity(
        roomId: String,
        userId: String,
        status: MemberStatus? = null,
        encryptedMemberKey: String? = null,
        updatedAtEpochMs: Long,
    ): RoomMemberRecord?

    fun softRemoveMember(
        roomId: String,
        userId: String,
        deletedAtEpochMs: Long,
    ): Boolean
}

/**
 * Persistence port for room invitation tokens (storing exclusively `tokenHash`).
 */
interface InviteRepository {
    fun create(invite: RoomInviteRecord): RoomInviteRecord

    fun findById(inviteId: String): RoomInviteRecord?

    fun findByTokenHash(tokenHash: String): RoomInviteRecord?

    fun listByRoom(roomId: String): List<RoomInviteRecord>

    fun incrementUsageIfAvailable(
        inviteId: String,
        nowEpochMs: Long,
    ): RoomInviteRecord?

    fun revoke(
        inviteId: String,
        revokedAtEpochMs: Long,
    ): Boolean
}

/**
 * Zero-Knowledge persistence port for room cards/items scoped by `(roomId, cardId)` to prevent IDOR.
 */
interface CardRepository {
    fun create(card: CardRecord): CardRecord

    fun findById(
        roomId: String,
        cardId: String,
        includeDeleted: Boolean = false,
    ): CardRecord?

    fun listByRoom(
        roomId: String,
        includeDeleted: Boolean = false,
    ): List<CardRecord>

    fun update(
        roomId: String,
        cardId: String,
        expectedVersion: Long,
        encryptedEnvelope: EncryptedEnvelope,
        updatedAtEpochMs: Long,
    ): CardRecord?

    fun softDelete(
        roomId: String,
        cardId: String,
        expectedVersion: Long,
        deletedAtEpochMs: Long,
        restoreCooldownUntilEpochMs: Long,
    ): CardRecord?

    fun restore(
        roomId: String,
        cardId: String,
        expectedVersion: Long,
        updatedAtEpochMs: Long,
    ): CardRecord?
}

/**
 * Append-only persistence port for monotonic room timeline events and cursor-based sync.
 */
interface TimelineRepository {
    fun append(event: TimelineEventRecord): TimelineEventRecord

    fun listByRoom(
        roomId: String,
        page: SequencePageRequest,
        limits: PaginationLimitsConfig = PaginationLimitsConfig(),
    ): SequencePageResult<TimelineEventRecord>

    fun latestSequence(roomId: String): Long
}

/**
 * Zero-Knowledge persistence port for checkout settlements and per-member balances.
 */
interface SettlementRepository {
    fun create(settlement: SettlementRecord): SettlementRecord

    fun findById(
        roomId: String,
        settlementId: String,
    ): SettlementRecord?

    fun listByRoom(
        roomId: String,
        paymentStatus: MemberPaymentStatus? = null,
    ): List<SettlementRecord>

    fun update(
        roomId: String,
        settlementId: String,
        expectedVersion: Long,
        paymentStatus: MemberPaymentStatus? = null,
        encryptedSummary: EncryptedEnvelope? = null,
        isImmutable: Boolean? = null,
        settledAtEpochMs: Long? = null,
        updatedAtEpochMs: Long,
    ): SettlementRecord?
}
