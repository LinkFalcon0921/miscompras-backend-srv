package com.miscompras.backend.contracts.domain

import com.miscompras.backend.contracts.config.PaginationLimitsConfig
import com.miscompras.core.contracts.SequencePageRequest
import com.miscompras.core.contracts.SequencePageResult
import com.miscompras.core.models.CardDto
import com.miscompras.core.models.CardState
import com.miscompras.core.models.EncryptedEnvelope
import com.miscompras.core.models.InviteAuditDto
import com.miscompras.core.models.LiveOperationalRole
import com.miscompras.core.models.MemberPaymentStatus
import com.miscompras.core.models.RoomMemberDto
import com.miscompras.core.models.RoomPermissionRole
import com.miscompras.core.models.RoomState
import com.miscompras.core.models.RoomSummaryDto
import com.miscompras.core.models.SettlementBalance
import com.miscompras.core.models.TimelineEntryDto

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

/**
 * Zero-Knowledge persistence port for collaborative shopping rooms.
 * Metadata is always stored opaquely via [EncryptedEnvelope].
 */
interface RoomRepository {
    suspend fun create(room: RoomSummaryDto): RoomSummaryDto

    suspend fun findById(roomId: String): RoomSummaryDto?

    suspend fun listByActor(
        actorId: String,
        page: SequencePageRequest,
        limits: PaginationLimitsConfig = PaginationLimitsConfig(),
    ): SequencePageResult<RoomSummaryDto>

    suspend fun updateState(
        roomId: String,
        newState: RoomState,
        newSequence: Long,
    ): RoomSummaryDto?

    suspend fun updateEncryptedMetadata(
        roomId: String,
        encryptedMetadata: EncryptedEnvelope,
        newSequence: Long,
    ): RoomSummaryDto?

    suspend fun softDelete(
        roomId: String,
        deletedByActorId: String,
        deletedAtUtc: String,
        newSequence: Long,
    ): Boolean

    suspend fun transferOwnership(
        roomId: String,
        newOwnerActorId: String,
    ): Boolean
}

/**
 * Zero-Knowledge persistence port for room cards/items.
 * Card payloads are stored exclusively as opaque [EncryptedEnvelope] blobs.
 */
interface CardRepository {
    suspend fun create(card: CardDto): CardDto

    suspend fun findById(
        roomId: String,
        cardId: String,
    ): CardDto?

    suspend fun listByRoom(
        roomId: String,
        page: SequencePageRequest,
        limits: PaginationLimitsConfig = PaginationLimitsConfig(),
    ): SequencePageResult<CardDto>

    suspend fun updateState(
        roomId: String,
        cardId: String,
        newState: CardState,
        actorId: String,
        newSequence: Long,
        restoreCooldownUntil: String? = null,
        updatedAtUtc: String,
    ): CardDto?

    suspend fun updateEncryptedPayload(
        roomId: String,
        cardId: String,
        encryptedPayload: EncryptedEnvelope,
        actorId: String,
        newSequence: Long,
        updatedAtUtc: String,
    ): CardDto?
}

/**
 * Persistence port for room memberships, permission/operational roles, and payment status.
 */
interface MemberRepository {
    suspend fun upsertMember(member: RoomMemberDto): RoomMemberDto

    suspend fun findMember(
        roomId: String,
        actorId: String,
    ): RoomMemberDto?

    suspend fun listMembers(roomId: String): List<RoomMemberDto>

    suspend fun updateRoles(
        roomId: String,
        actorId: String,
        permissionRole: RoomPermissionRole? = null,
        operationalRole: LiveOperationalRole? = null,
    ): RoomMemberDto?

    suspend fun updatePaymentStatus(
        roomId: String,
        actorId: String,
        paymentStatus: MemberPaymentStatus,
        paymentProofBlobId: String? = null,
    ): RoomMemberDto?

    suspend fun removeMember(
        roomId: String,
        actorId: String,
    ): Boolean
}

/**
 * Persistence port for room invitation tokens and redemption audit trails.
 */
interface InviteRepository {
    suspend fun createInvite(invite: InviteAuditDto): InviteAuditDto

    suspend fun findById(inviteId: String): InviteAuditDto?

    suspend fun listByRoom(roomId: String): List<InviteAuditDto>

    suspend fun incrementUsage(inviteId: String): InviteAuditDto?

    suspend fun revoke(inviteId: String): Boolean
}

/**
 * Append-only persistence port for monotonic room timeline events and cursor-based sync.
 */
interface TimelineRepository {
    suspend fun append(entry: TimelineEntryDto): TimelineEntryDto

    suspend fun listByRoom(
        roomId: String,
        page: SequencePageRequest,
        limits: PaginationLimitsConfig = PaginationLimitsConfig(),
    ): SequencePageResult<TimelineEntryDto>

    suspend fun latestSequence(roomId: String): Long
}

/**
 * Zero-Knowledge persistence port for checkout settlements and per-member balances.
 */
interface SettlementRepository {
    suspend fun saveEncryptedSettlement(
        roomId: String,
        encryptedSettlement: EncryptedEnvelope,
        balance: SettlementBalance,
        updatedAtUtc: String,
    )

    suspend fun findLatestEncryptedSettlement(roomId: String): EncryptedEnvelope?

    suspend fun findBalance(roomId: String): SettlementBalance?
}
