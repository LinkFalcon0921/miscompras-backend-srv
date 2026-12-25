package com.miscompras.backend.infrastructure.db.tables

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table

/**
 * Exposed 1.6.2 DSL mapping for `room_invites` (`V2__init_domain_schema.sql`).
 */
object RoomInvitesTable : Table("room_invites") {
    val id = varchar("id", 36)
    val roomId = varchar("room_id", 36).references(RoomsTable.id, onDelete = ReferenceOption.RESTRICT)
    val createdByUserId = varchar("created_by_user_id", 36)
    val tokenHash = varchar("token_hash", 128).uniqueIndex()
    val maxUses = integer("max_uses")
    val currentUses = integer("current_uses").default(0)
    val expiresAtEpochMs = long("expires_at_epoch_ms")
    val revokedAtEpochMs = long("revoked_at_epoch_ms").nullable()
    val createdAtEpochMs = long("created_at_epoch_ms")

    override val primaryKey = PrimaryKey(id)

    init {
        foreignKey(
            roomId to RoomMembersTable.roomId,
            createdByUserId to RoomMembersTable.userId,
            onDelete = ReferenceOption.RESTRICT,
            name = "fk_room_invites_creator_member",
        )
        index("idx_room_invites_room_id", isUnique = false, roomId)
    }
}
