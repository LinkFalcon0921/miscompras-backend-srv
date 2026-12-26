package com.miscompras.backend.infrastructure.db.repositories

import com.miscompras.backend.contracts.domain.MemberRepository
import com.miscompras.backend.contracts.domain.RoomMemberRecord
import com.miscompras.backend.infrastructure.db.tables.RoomMembersTable
import com.miscompras.core.models.LiveOperationalRole
import com.miscompras.core.models.MemberPaymentStatus
import com.miscompras.core.models.MemberStatus
import com.miscompras.core.models.RoomPermissionRole
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update

class DefaultMemberRepository(
    private val sqlExceptionMapper: SqlExceptionMapper,
) : MemberRepository {
    override fun addMember(member: RoomMemberRecord): RoomMemberRecord =
        sqlExceptionMapper.runMapped {
            RoomMembersTable.insert {
                it[roomId] = member.roomId
                it[userId] = member.userId
                it[permissionRole] = member.permissionRole.name
                it[operationalRole] = member.operationalRole.name
                it[paymentStatus] = member.paymentStatus.name
                it[paymentProofBlobId] = member.paymentProofBlobId
                it[status] = member.status.name
                it[encryptedMemberKey] = member.encryptedMemberKey
                it[joinedAtEpochMs] = member.joinedAtEpochMs
                it[updatedAtEpochMs] = member.updatedAtEpochMs
                it[deletedAtEpochMs] = member.deletedAtEpochMs
            }
            member
        }

    override fun findMember(
        roomId: String,
        userId: String,
        includeDeleted: Boolean,
    ): RoomMemberRecord? =
        sqlExceptionMapper.runMapped {
            RoomMembersTable
                .selectAll()
                .where {
                    val base = (RoomMembersTable.roomId eq roomId) and (RoomMembersTable.userId eq userId)
                    if (includeDeleted) base else base and RoomMembersTable.deletedAtEpochMs.isNull()
                }.singleOrNull()
                ?.toMemberRecord()
        }

    override fun listActiveMembers(roomId: String): List<RoomMemberRecord> =
        sqlExceptionMapper.runMapped {
            RoomMembersTable
                .selectAll()
                .where {
                    (RoomMembersTable.roomId eq roomId) and RoomMembersTable.deletedAtEpochMs.isNull()
                }.orderBy(RoomMembersTable.joinedAtEpochMs to SortOrder.ASC)
                .map { it.toMemberRecord() }
        }

    override fun updateRoles(
        roomId: String,
        userId: String,
        permissionRole: RoomPermissionRole?,
        operationalRole: LiveOperationalRole?,
        updatedAtEpochMs: Long,
    ): RoomMemberRecord? =
        sqlExceptionMapper.runMapped {
            val updated =
                RoomMembersTable.update({
                    (RoomMembersTable.roomId eq roomId) and
                        (RoomMembersTable.userId eq userId) and
                        RoomMembersTable.deletedAtEpochMs.isNull()
                }) { row ->
                    if (permissionRole != null) row[RoomMembersTable.permissionRole] = permissionRole.name
                    if (operationalRole != null) row[RoomMembersTable.operationalRole] = operationalRole.name
                    row[RoomMembersTable.updatedAtEpochMs] = updatedAtEpochMs
                }
            if (updated == 0) null else findMember(roomId, userId, includeDeleted = false)
        }

    override fun updatePayment(
        roomId: String,
        userId: String,
        paymentStatus: MemberPaymentStatus,
        paymentProofBlobId: String?,
        updatedAtEpochMs: Long,
    ): RoomMemberRecord? =
        sqlExceptionMapper.runMapped {
            val updated =
                RoomMembersTable.update({
                    (RoomMembersTable.roomId eq roomId) and
                        (RoomMembersTable.userId eq userId) and
                        RoomMembersTable.deletedAtEpochMs.isNull()
                }) { row ->
                    row[RoomMembersTable.paymentStatus] = paymentStatus.name
                    row[RoomMembersTable.paymentProofBlobId] = paymentProofBlobId
                    row[RoomMembersTable.updatedAtEpochMs] = updatedAtEpochMs
                }
            if (updated == 0) null else findMember(roomId, userId, includeDeleted = false)
        }

    override fun updateMemberSecurity(
        roomId: String,
        userId: String,
        status: MemberStatus?,
        encryptedMemberKey: String?,
        updatedAtEpochMs: Long,
    ): RoomMemberRecord? =
        sqlExceptionMapper.runMapped {
            val updated =
                RoomMembersTable.update({
                    (RoomMembersTable.roomId eq roomId) and
                        (RoomMembersTable.userId eq userId) and
                        RoomMembersTable.deletedAtEpochMs.isNull()
                }) { row ->
                    if (status != null) row[RoomMembersTable.status] = status.name
                    if (encryptedMemberKey != null) row[RoomMembersTable.encryptedMemberKey] = encryptedMemberKey
                    row[RoomMembersTable.updatedAtEpochMs] = updatedAtEpochMs
                }
            if (updated == 0) null else findMember(roomId, userId, includeDeleted = false)
        }

    override fun softRemoveMember(
        roomId: String,
        userId: String,
        deletedAtEpochMs: Long,
    ): Boolean =
        sqlExceptionMapper.runMapped {
            val updated =
                RoomMembersTable.update({
                    (RoomMembersTable.roomId eq roomId) and
                        (RoomMembersTable.userId eq userId) and
                        RoomMembersTable.deletedAtEpochMs.isNull()
                }) { row ->
                    row[RoomMembersTable.status] = MemberStatus.REMOVED.name
                    row[RoomMembersTable.deletedAtEpochMs] = deletedAtEpochMs
                    row[RoomMembersTable.updatedAtEpochMs] = deletedAtEpochMs
                }
            updated > 0
        }

    private fun ResultRow.toMemberRecord(): RoomMemberRecord =
        RoomMemberRecord(
            roomId = this[RoomMembersTable.roomId],
            userId = this[RoomMembersTable.userId],
            permissionRole = RoomPermissionRole.valueOf(this[RoomMembersTable.permissionRole]),
            operationalRole = LiveOperationalRole.valueOf(this[RoomMembersTable.operationalRole]),
            paymentStatus = MemberPaymentStatus.valueOf(this[RoomMembersTable.paymentStatus]),
            paymentProofBlobId = this[RoomMembersTable.paymentProofBlobId],
            status = MemberStatus.valueOf(this[RoomMembersTable.status]),
            encryptedMemberKey = this[RoomMembersTable.encryptedMemberKey],
            joinedAtEpochMs = this[RoomMembersTable.joinedAtEpochMs],
            updatedAtEpochMs = this[RoomMembersTable.updatedAtEpochMs],
            deletedAtEpochMs = this[RoomMembersTable.deletedAtEpochMs],
        )
}
