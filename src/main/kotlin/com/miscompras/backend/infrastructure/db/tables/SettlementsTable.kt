package com.miscompras.backend.infrastructure.db.tables

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table

/**
 * Exposed 1.6.2 DSL mapping for `settlements` (`V2__init_domain_schema.sql`).
 */
object SettlementsTable : Table("settlements") {
    val id = varchar("id", 36)
    val roomId = varchar("room_id", 36).references(RoomsTable.id, onDelete = ReferenceOption.RESTRICT)
    val payerUserId = varchar("payer_user_id", 36)
    val payeeUserId = varchar("payee_user_id", 36)
    val paymentStatus = varchar("payment_status", 32)
    val encryptedSummary = text("encrypted_summary")
    val isImmutable = bool("is_immutable").default(false)
    val createdAtEpochMs = long("created_at_epoch_ms")
    val updatedAtEpochMs = long("updated_at_epoch_ms")
    val settledAtEpochMs = long("settled_at_epoch_ms").nullable()
    val version = long("version").default(1L)

    override val primaryKey = PrimaryKey(id)

    init {
        foreignKey(
            roomId to RoomMembersTable.roomId,
            payerUserId to RoomMembersTable.userId,
            onDelete = ReferenceOption.RESTRICT,
            name = "fk_settlements_payer_member",
        )
        foreignKey(
            roomId to RoomMembersTable.roomId,
            payeeUserId to RoomMembersTable.userId,
            onDelete = ReferenceOption.RESTRICT,
            name = "fk_settlements_payee_member",
        )
        index("idx_settlements_room_id_payment_status", isUnique = false, roomId, paymentStatus)
    }
}
