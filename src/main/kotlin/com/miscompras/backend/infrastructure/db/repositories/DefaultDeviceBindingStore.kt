package com.miscompras.backend.infrastructure.db.repositories

import com.miscompras.backend.contracts.auth.AnonymousSessionRecord
import com.miscompras.backend.contracts.auth.DeviceBindingStore
import com.miscompras.backend.infrastructure.db.tables.AnonymousAuthSessionsTable
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update

/**
 * Synchronous JDBC [DeviceBindingStore] implementation executed inside `TransactionRunner`
 * (`dbDispatcher` bounded with `limitedParallelism(maxPoolSize)` + `MDCContext()`).
 */
class DefaultDeviceBindingStore(
    private val sqlExceptionMapper: SqlExceptionMapper,
) : DeviceBindingStore {
    override fun findActiveByDeviceHash(
        deviceHash: String,
        nowEpochMs: Long,
    ): AnonymousSessionRecord? =
        sqlExceptionMapper.runMapped {
            AnonymousAuthSessionsTable
                .selectAll()
                .where {
                    (AnonymousAuthSessionsTable.deviceHash eq deviceHash) and
                        AnonymousAuthSessionsTable.revokedAtEpochMs.isNull() and
                        (AnonymousAuthSessionsTable.expiresAtEpochMs greater nowEpochMs)
                }.singleOrNull()
                ?.toRecord()
        }

    override fun findByRefreshTokenHash(refreshTokenHash: String): AnonymousSessionRecord? =
        sqlExceptionMapper.runMapped {
            AnonymousAuthSessionsTable
                .selectAll()
                .where { AnonymousAuthSessionsTable.refreshTokenHash eq refreshTokenHash }
                .singleOrNull()
                ?.toRecord()
        }

    override fun create(record: AnonymousSessionRecord): AnonymousSessionRecord =
        sqlExceptionMapper.runMapped {
            AnonymousAuthSessionsTable.insert {
                it[id] = record.id
                it[deviceHash] = record.deviceHash
                it[userId] = record.userId
                it[refreshTokenHash] = record.refreshTokenHash
                it[createdAtEpochMs] = record.createdAtEpochMs
                it[expiresAtEpochMs] = record.expiresAtEpochMs
                it[revokedAtEpochMs] = record.revokedAtEpochMs
            }
            record
        }

    override fun rotateRefreshToken(
        sessionId: String,
        expectedRefreshTokenHash: String,
        newRefreshTokenHash: String,
        nowEpochMs: Long,
    ): AnonymousSessionRecord? =
        sqlExceptionMapper.runMapped {
            val updated =
                AnonymousAuthSessionsTable.update({
                    (AnonymousAuthSessionsTable.id eq sessionId) and
                        (AnonymousAuthSessionsTable.refreshTokenHash eq expectedRefreshTokenHash) and
                        AnonymousAuthSessionsTable.revokedAtEpochMs.isNull() and
                        (AnonymousAuthSessionsTable.expiresAtEpochMs greater nowEpochMs)
                }) { row ->
                    row[refreshTokenHash] = newRefreshTokenHash
                }
            if (updated == 0) {
                null
            } else {
                AnonymousAuthSessionsTable
                    .selectAll()
                    .where { AnonymousAuthSessionsTable.id eq sessionId }
                    .singleOrNull()
                    ?.toRecord()
            }
        }

    override fun revokeByUserId(
        userId: String,
        revokedAtEpochMs: Long,
    ): Int =
        sqlExceptionMapper.runMapped {
            AnonymousAuthSessionsTable.update({
                (AnonymousAuthSessionsTable.userId eq userId) and
                    AnonymousAuthSessionsTable.revokedAtEpochMs.isNull()
            }) { row ->
                row[AnonymousAuthSessionsTable.revokedAtEpochMs] = revokedAtEpochMs
            }
        }

    override fun deleteByDeviceHash(deviceHash: String): Int =
        sqlExceptionMapper.runMapped {
            AnonymousAuthSessionsTable.deleteWhere {
                AnonymousAuthSessionsTable.deviceHash eq deviceHash
            }
        }

    private fun ResultRow.toRecord(): AnonymousSessionRecord =
        AnonymousSessionRecord(
            id = this[AnonymousAuthSessionsTable.id],
            deviceHash = this[AnonymousAuthSessionsTable.deviceHash],
            userId = this[AnonymousAuthSessionsTable.userId],
            refreshTokenHash = this[AnonymousAuthSessionsTable.refreshTokenHash],
            createdAtEpochMs = this[AnonymousAuthSessionsTable.createdAtEpochMs],
            expiresAtEpochMs = this[AnonymousAuthSessionsTable.expiresAtEpochMs],
            revokedAtEpochMs = this[AnonymousAuthSessionsTable.revokedAtEpochMs],
        )
}
