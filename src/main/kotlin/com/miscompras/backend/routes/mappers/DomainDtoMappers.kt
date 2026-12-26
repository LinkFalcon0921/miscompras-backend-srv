package com.miscompras.backend.routes.mappers

import com.miscompras.backend.contracts.domain.CardRecord
import com.miscompras.backend.contracts.domain.RoomInviteRecord
import com.miscompras.backend.contracts.domain.RoomMemberRecord
import com.miscompras.backend.contracts.domain.RoomRecord
import com.miscompras.backend.contracts.domain.RoomSnapshotResult
import com.miscompras.backend.contracts.domain.SettlementRecord
import com.miscompras.backend.contracts.domain.TimelineEventRecord
import com.miscompras.core.contracts.GetRoomSnapshotResponse
import com.miscompras.core.models.CardRecordDto
import com.miscompras.core.models.RoomDto
import com.miscompras.core.models.RoomInviteSummaryDto
import com.miscompras.core.models.RoomMemberSummaryDto
import com.miscompras.core.models.SettlementDto
import com.miscompras.core.models.TimelineEventDto

fun RoomRecord.toDto(): RoomDto =
    RoomDto(
        id = id,
        lifecycleMode = lifecycleMode,
        ownerUserId = ownerUserId,
        status = status,
        encryptedMetadata = encryptedMetadata,
        isImmutable = isImmutable,
        currentSequence = currentSequence,
        expiresAtEpochMs = expiresAtEpochMs,
        createdAtEpochMs = createdAtEpochMs,
        updatedAtEpochMs = updatedAtEpochMs,
        deletedAtEpochMs = deletedAtEpochMs,
        restoreCooldownUntilEpochMs = restoreCooldownUntilEpochMs,
        version = version,
    )

/**
 * Zero-Knowledge member summary mapper: intentionally excludes `encryptedMemberKey`.
 */
fun RoomMemberRecord.toSummaryDto(): RoomMemberSummaryDto =
    RoomMemberSummaryDto(
        roomId = roomId,
        userId = userId,
        permissionRole = permissionRole,
        operationalRole = operationalRole,
        paymentStatus = paymentStatus,
        paymentProofBlobId = paymentProofBlobId,
        status = status,
        joinedAtEpochMs = joinedAtEpochMs,
        updatedAtEpochMs = updatedAtEpochMs,
    )

/**
 * Zero-Knowledge invite summary mapper: intentionally excludes `tokenHash`.
 */
fun RoomInviteRecord.toSummaryDto(): RoomInviteSummaryDto =
    RoomInviteSummaryDto(
        id = id,
        roomId = roomId,
        createdByUserId = createdByUserId,
        maxUses = maxUses,
        currentUses = currentUses,
        expiresAtEpochMs = expiresAtEpochMs,
        revokedAtEpochMs = revokedAtEpochMs,
        createdAtEpochMs = createdAtEpochMs,
    )

fun CardRecord.toDto(): CardRecordDto =
    CardRecordDto(
        id = id,
        roomId = roomId,
        createdByUserId = createdByUserId,
        encryptedEnvelope = encryptedEnvelope,
        envelopeByteSize = envelopeByteSize,
        schemaVersion = schemaVersion,
        isImmutable = isImmutable,
        createdAtEpochMs = createdAtEpochMs,
        updatedAtEpochMs = updatedAtEpochMs,
        deletedAtEpochMs = deletedAtEpochMs,
        restoreCooldownUntilEpochMs = restoreCooldownUntilEpochMs,
        version = version,
    )

fun TimelineEventRecord.toDto(): TimelineEventDto =
    TimelineEventDto(
        id = id,
        roomId = roomId,
        actorUserId = actorUserId,
        sequenceNumber = sequenceNumber,
        eventType = eventType,
        targetEntityId = targetEntityId,
        encryptedPayload = encryptedPayload,
        occurredAtEpochMs = occurredAtEpochMs,
    )

fun SettlementRecord.toDto(): SettlementDto =
    SettlementDto(
        id = id,
        roomId = roomId,
        payerUserId = payerUserId,
        payeeUserId = payeeUserId,
        paymentStatus = paymentStatus,
        encryptedSummary = encryptedSummary,
        isImmutable = isImmutable,
        createdAtEpochMs = createdAtEpochMs,
        updatedAtEpochMs = updatedAtEpochMs,
        settledAtEpochMs = settledAtEpochMs,
        version = version,
    )

fun RoomSnapshotResult.toResponse(): GetRoomSnapshotResponse =
    GetRoomSnapshotResponse(
        room = room.toDto(),
        members = members.map { it.toSummaryDto() },
        cards = cards.map { it.toDto() },
        settlements = settlements.map { it.toDto() },
        snapshotSequence = snapshotSequence,
        serverTimeEpochMs = serverTimeEpochMs,
    )
