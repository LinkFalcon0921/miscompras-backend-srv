package com.miscompras.backend.infrastructure.db.tables

import org.jetbrains.exposed.v1.core.Table

/**
 * Exposed table mapping for `anonymous_auth_sessions` (`V3__anonymous_auth_sessions.sql`).
 */
object AnonymousAuthSessionsTable : Table("anonymous_auth_sessions") {
    val id = varchar("id", 36)
    val deviceHash = varchar("device_hash", 128).uniqueIndex()
    val userId = varchar("user_id", 36)
    val refreshTokenHash = varchar("refresh_token_hash", 128).uniqueIndex()
    val createdAtEpochMs = long("created_at_epoch_ms")
    val expiresAtEpochMs = long("expires_at_epoch_ms")
    val revokedAtEpochMs = long("revoked_at_epoch_ms").nullable()

    override val primaryKey = PrimaryKey(id)
}
