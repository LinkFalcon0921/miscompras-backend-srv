package com.miscompras.backend.infrastructure.db.tables

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table

/**
 * Exposed 1.6.2 DSL mapping for `room_members` (`V2__init_domain_schema.sql`).
 * Composite primary key `(room_id, user_id)` also serves as target for anti-IDOR composite FKs.
 */
object RoomMembersTable : Table("room_members") {
    val roomId = varchar("room_id", 36).references(RoomsTable.id, onDelete = ReferenceOption.RESTRICT)
    val userId = varchar("user_id", 36)
    val permissionRole = varchar("permission_role", 32)
    val operationalRole = varchar("operational_role", 32)
    val paymentStatus = varchar("payment_status", 32)
    val paymentProofBlobId = varchar("payment_proof_blob_id", 128).nullable()
    val status = varchar("status", 32)
    val encryptedMemberKey = text("encrypted_member_key")
    val joinedAtEpochMs = long("joined_at_epoch_ms")
    val updatedAtEpochMs = long("updated_at_epoch_ms")
    val deletedAtEpochMs = long("deleted_at_epoch_ms").nullable()

    override val primaryKey = PrimaryKey(roomId, userId)

    init {
        index("idx_room_members_user_id", isUnique = false, userId)
    }
}
