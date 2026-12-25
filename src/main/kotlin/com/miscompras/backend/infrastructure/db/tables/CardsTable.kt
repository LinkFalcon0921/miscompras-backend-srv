package com.miscompras.backend.infrastructure.db.tables

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table

/**
 * Exposed 1.6.2 DSL mapping for `cards` (`V2__init_domain_schema.sql`).
 * Stores opaque Zero-Knowledge [com.miscompras.core.models.EncryptedEnvelope] payloads in `TEXT`.
 */
object CardsTable : Table("cards") {
    val id = varchar("id", 36)
    val roomId = varchar("room_id", 36).references(RoomsTable.id, onDelete = ReferenceOption.RESTRICT)
    val createdByUserId = varchar("created_by_user_id", 36)
    val encryptedEnvelope = text("encrypted_envelope")
    val envelopeByteSize = integer("envelope_byte_size")
    val schemaVersion = integer("schema_version").default(1)
    val isImmutable = bool("is_immutable").default(false)
    val createdAtEpochMs = long("created_at_epoch_ms")
    val updatedAtEpochMs = long("updated_at_epoch_ms")
    val deletedAtEpochMs = long("deleted_at_epoch_ms").nullable()
    val restoreCooldownUntilEpochMs = long("restore_cooldown_until_epoch_ms").nullable()
    val version = long("version").default(1L)

    override val primaryKey = PrimaryKey(id)

    init {
        foreignKey(
            roomId to RoomMembersTable.roomId,
            createdByUserId to RoomMembersTable.userId,
            onDelete = ReferenceOption.RESTRICT,
            name = "fk_cards_creator_member",
        )
        index("idx_cards_room_id_deleted_at", isUnique = false, roomId, deletedAtEpochMs)
    }
}
