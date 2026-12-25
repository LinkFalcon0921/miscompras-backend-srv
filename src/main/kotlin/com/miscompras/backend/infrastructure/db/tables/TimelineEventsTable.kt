package com.miscompras.backend.infrastructure.db.tables

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table

/**
 * Exposed 1.6.2 DSL mapping for `timeline_events` (`V2__init_domain_schema.sql`).
 */
object TimelineEventsTable : Table("timeline_events") {
    val id = varchar("id", 36)
    val roomId = varchar("room_id", 36).references(RoomsTable.id, onDelete = ReferenceOption.RESTRICT)
    val actorUserId = varchar("actor_user_id", 36)
    val sequenceNumber = long("sequence_number")
    val eventType = varchar("event_type", 64)
    val targetEntityId = varchar("target_entity_id", 36).nullable()
    val encryptedPayload = text("encrypted_payload")
    val occurredAtEpochMs = long("occurred_at_epoch_ms")

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex("uq_timeline_events_room_sequence", roomId, sequenceNumber)
        foreignKey(
            roomId to RoomMembersTable.roomId,
            actorUserId to RoomMembersTable.userId,
            onDelete = ReferenceOption.RESTRICT,
            name = "fk_timeline_events_actor_member",
        )
        index("idx_timeline_events_room_id_occurred_at", isUnique = false, roomId, occurredAtEpochMs)
    }
}
