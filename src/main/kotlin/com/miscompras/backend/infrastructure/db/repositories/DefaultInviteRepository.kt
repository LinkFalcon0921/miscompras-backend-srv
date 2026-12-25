package com.miscompras.backend.infrastructure.db.repositories

import com.miscompras.backend.contracts.domain.InviteRepository
import com.miscompras.backend.contracts.domain.RoomInviteRecord
import com.miscompras.backend.infrastructure.db.tables.RoomInvitesTable
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.core.plus
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update

class DefaultInviteRepository : InviteRepository {
    override suspend fun create(invite: RoomInviteRecord): RoomInviteRecord =
        SqlExceptionMapper.runMapped {
            RoomInvitesTable.insert {
                it[id] = invite.id
                it[roomId] = invite.roomId
                it[createdByUserId] = invite.createdByUserId
                it[tokenHash] = invite.tokenHash
                it[maxUses] = invite.maxUses
                it[currentUses] = invite.currentUses
                it[expiresAtEpochMs] = invite.expiresAtEpochMs
                it[revokedAtEpochMs] = invite.revokedAtEpochMs
                it[createdAtEpochMs] = invite.createdAtEpochMs
            }
            invite
        }

    override suspend fun findById(inviteId: String): RoomInviteRecord? =
        SqlExceptionMapper.runMapped {
            RoomInvitesTable
                .selectAll()
                .where { RoomInvitesTable.id eq inviteId }
                .singleOrNull()
                ?.toInviteRecord()
        }

    override suspend fun findByTokenHash(tokenHash: String): RoomInviteRecord? =
        SqlExceptionMapper.runMapped {
            RoomInvitesTable
                .selectAll()
                .where { RoomInvitesTable.tokenHash eq tokenHash }
                .singleOrNull()
                ?.toInviteRecord()
        }

    override suspend fun listByRoom(roomId: String): List<RoomInviteRecord> =
        SqlExceptionMapper.runMapped {
            RoomInvitesTable
                .selectAll()
                .where { RoomInvitesTable.roomId eq roomId }
                .orderBy(RoomInvitesTable.createdAtEpochMs to SortOrder.DESC)
                .map { it.toInviteRecord() }
        }

    override suspend fun incrementUsageIfAvailable(
        inviteId: String,
        nowEpochMs: Long,
    ): RoomInviteRecord? =
        SqlExceptionMapper.runMapped {
            val updated =
                RoomInvitesTable.update({
                    (RoomInvitesTable.id eq inviteId) and
                        (RoomInvitesTable.currentUses less RoomInvitesTable.maxUses) and
                        (RoomInvitesTable.expiresAtEpochMs greater nowEpochMs) and
                        RoomInvitesTable.revokedAtEpochMs.isNull()
                }) { row ->
                    row[currentUses] = currentUses + 1
                }
            if (updated == 0) null else findById(inviteId)
        }

    override suspend fun revoke(
        inviteId: String,
        revokedAtEpochMs: Long,
    ): Boolean =
        SqlExceptionMapper.runMapped {
            val updated =
                RoomInvitesTable.update({
                    (RoomInvitesTable.id eq inviteId) and RoomInvitesTable.revokedAtEpochMs.isNull()
                }) { row ->
                    row[RoomInvitesTable.revokedAtEpochMs] = revokedAtEpochMs
                }
            updated > 0
        }

    private fun ResultRow.toInviteRecord(): RoomInviteRecord =
        RoomInviteRecord(
            id = this[RoomInvitesTable.id],
            roomId = this[RoomInvitesTable.roomId],
            createdByUserId = this[RoomInvitesTable.createdByUserId],
            tokenHash = this[RoomInvitesTable.tokenHash],
            maxUses = this[RoomInvitesTable.maxUses],
            currentUses = this[RoomInvitesTable.currentUses],
            expiresAtEpochMs = this[RoomInvitesTable.expiresAtEpochMs],
            revokedAtEpochMs = this[RoomInvitesTable.revokedAtEpochMs],
            createdAtEpochMs = this[RoomInvitesTable.createdAtEpochMs],
        )
}
