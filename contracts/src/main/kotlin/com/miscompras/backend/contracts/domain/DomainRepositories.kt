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
    val status: String = STATUS_ACTIVE,
    val encryptedMemberKey: String,
    val joinedAtEpochMs: Long,
    val updatedAtEpochMs: Long,
    val deletedAtEpochMs: Long? = null,
) {
    companion object {
        const val STATUS_ACTIVE: String = "ACTIVE"
        const val STATUS_REMOVED: String = "REMOVED"
    }
}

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
    suspend fun create(room: RoomRecord): RoomRecord

    suspend fun findById(
        roomId: String,
        includeDeleted: Boolean = false,
    ): RoomRecord?

    suspend fun listByUserId(
        userId: String,
        includeDeleted: Boolean = false,
    ): List<RoomRecord>

    suspend fun update(
        roomId: String,
        expectedVersion: Long,
        status: RoomState? = null,
        encryptedMetadata: EncryptedEnvelope? = null,
        isImmutable: Boolean? = null,
        updatedAtEpochMs: Long,
    ): RoomRecord?

    suspend fun softDelete(
        roomId: String,
        expectedVersion: Long,
        deletedAtEpochMs: Long,
        restoreCooldownUntilEpochMs: Long,
    ): RoomRecord?

    suspend fun restore(
        roomId: String,
        expectedVersion: Long,
        updatedAtEpochMs: Long,
    ): RoomRecord?

    suspend fun incrementAndGetSequence(roomId: String): Long
}

/**
 * Persistence port for room memberships, permission/operational roles, and payment status.
 */
interface MemberRepository {
    suspend fun addMember(member: RoomMemberRecord): RoomMemberRecord

    suspend fun findMember(
        roomId: String,
        userId: String,
        includeDeleted: Boolean = false,
    ): RoomMemberRecord?

    suspend fun listActiveMembers(roomId: String): List<RoomMemberRecord>

    suspend fun updateRoles(
        roomId: String,
        userId: String,
        permissionRole: RoomPermissionRole? = null,
        operationalRole: LiveOperationalRole? = null,
        updatedAtEpochMs: Long,
    ): RoomMemberRecord?

    suspend fun updatePayment(
        roomId: String,
        userId: String,
        paymentStatus: MemberPaymentStatus,
        paymentProofBlobId: String? = null,
        updatedAtEpochMs: Long,
    ): RoomMemberRecord?

    suspend fun updateMemberSecurity(
        roomId: String,
        userId: String,
        status: String? = null,
        encryptedMemberKey: String? = null,
        updatedAtEpochMs: Long,
    ): RoomMemberRecord?

    suspend fun softRemoveMember(
        roomId: String,
        userId: String,
        deletedAtEpochMs: Long,
    ): Boolean
}

/**
 * Persistence port for room invitation tokens (storing exclusively `tokenHash`).
 */
interface InviteRepository {
    suspend fun create(invite: RoomInviteRecord): RoomInviteRecord

    suspend fun findById(inviteId: String): RoomInviteRecord?

    suspend fun findByTokenHash(tokenHash: String): RoomInviteRecord?

    suspend fun listByRoom(roomId: String): List<RoomInviteRecord>

    suspend fun incrementUsageIfAvailable(
        inviteId: String,
        nowEpochMs: Long,
    ): RoomInviteRecord?

    suspend fun revoke(
        inviteId: String,
        revokedAtEpochMs: Long,
    ): Boolean
}

/**
 * Zero-Knowledge persistence port for room cards/items scoped by `(roomId, cardId)` to prevent IDOR.
 */
interface CardRepository {
    suspend fun create(card: CardRecord): CardRecord

    suspend fun findById(
        roomId: String,
        cardId: String,
        includeDeleted: Boolean = false,
    ): CardRecord?

    suspend fun listByRoom(
        roomId: String,
        includeDeleted: Boolean = false,
    ): List<CardRecord>

    suspend fun update(
        roomId: String,
        cardId: String,
        expectedVersion: Long,
        encryptedEnvelope: EncryptedEnvelope,
        updatedAtEpochMs: Long,
    ): CardRecord?

    suspend fun softDelete(
        roomId: String,
        cardId: String,
        expectedVersion: Long,
        deletedAtEpochMs: Long,
        restoreCooldownUntilEpochMs: Long,
    ): CardRecord?

    suspend fun restore(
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
    suspend fun append(event: TimelineEventRecord): TimelineEventRecord

    suspend fun listByRoom(
        roomId: String,
        page: SequencePageRequest,
        limits: PaginationLimitsConfig = PaginationLimitsConfig(),
    ): SequencePageResult<TimelineEventRecord>

    suspend fun latestSequence(roomId: String): Long
}

/**
 * Zero-Knowledge persistence port for checkout settlements and per-member balances.
 */
interface SettlementRepository {
    suspend fun create(settlement: SettlementRecord): SettlementRecord

    suspend fun findById(
        roomId: String,
        settlementId: String,
    ): SettlementRecord?

    suspend fun listByRoom(
        roomId: String,
        paymentStatus: MemberPaymentStatus? = null,
    ): List<SettlementRecord>

    suspend fun update(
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
