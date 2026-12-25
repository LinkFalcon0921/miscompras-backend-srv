package com.miscompras.backend.infrastructure.db.tables

import org.jetbrains.exposed.v1.core.Table

/**
 * Exposed 1.6.2 DSL mapping for `rooms` (`V2__init_domain_schema.sql`).
 * Portable across SQLite/Turso and PostgreSQL under Zero-Knowledge E2EE.
 */
object RoomsTable : Table("rooms") {
    val id = varchar("id", 36)
    val lifecycleMode = varchar("lifecycle_mode", 32)
    val ownerUserId = varchar("owner_user_id", 36)
    val status = varchar("status", 32)
    val encryptedMetadata = text("encrypted_metadata")
    val isImmutable = bool("is_immutable").default(false)
    val currentSequence = long("current_sequence").default(0L)
    val expiresAtEpochMs = long("expires_at_epoch_ms").nullable()
    val createdAtEpochMs = long("created_at_epoch_ms")
    val updatedAtEpochMs = long("updated_at_epoch_ms")
    val deletedAtEpochMs = long("deleted_at_epoch_ms").nullable()
    val restoreCooldownUntilEpochMs = long("restore_cooldown_until_epoch_ms").nullable()
    val version = long("version").default(1L)

    override val primaryKey = PrimaryKey(id)
}
