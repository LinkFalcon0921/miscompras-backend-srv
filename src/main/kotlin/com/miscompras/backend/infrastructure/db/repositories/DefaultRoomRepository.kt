package com.miscompras.backend.infrastructure.db.repositories

import com.miscompras.backend.contracts.common.BackendDomainException
import com.miscompras.backend.contracts.domain.RoomRecord
import com.miscompras.backend.contracts.domain.RoomRepository
import com.miscompras.backend.infrastructure.db.tables.RoomMembersTable
import com.miscompras.backend.infrastructure.db.tables.RoomsTable
import com.miscompras.core.contracts.ApiErrorCode
import com.miscompras.core.models.EncryptedEnvelope
import com.miscompras.core.models.RoomLifecycleMode
import com.miscompras.core.models.RoomState
import com.miscompras.core.models.createCoreJson
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.plus
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update

class DefaultRoomRepository(
    private val json: Json = createCoreJson(),
) : RoomRepository {
    override suspend fun create(room: RoomRecord): RoomRecord =
        SqlExceptionMapper.runMapped {
            RoomsTable.insert {
                it[id] = room.id
                it[lifecycleMode] = room.lifecycleMode.name
                it[ownerUserId] = room.ownerUserId
                it[status] = room.status.name
                it[encryptedMetadata] = json.encodeToString(room.encryptedMetadata)
                it[isImmutable] = room.isImmutable
                it[currentSequence] = room.currentSequence
                it[expiresAtEpochMs] = room.expiresAtEpochMs
                it[createdAtEpochMs] = room.createdAtEpochMs
                it[updatedAtEpochMs] = room.updatedAtEpochMs
                it[deletedAtEpochMs] = room.deletedAtEpochMs
                it[restoreCooldownUntilEpochMs] = room.restoreCooldownUntilEpochMs
                it[version] = room.version
            }
            room
        }

    override suspend fun findById(
        roomId: String,
        includeDeleted: Boolean,
    ): RoomRecord? =
        SqlExceptionMapper.runMapped {
            RoomsTable
                .selectAll()
                .where {
                    if (includeDeleted) {
                        RoomsTable.id eq roomId
                    } else {
                        (RoomsTable.id eq roomId) and RoomsTable.deletedAtEpochMs.isNull()
                    }
                }.singleOrNull()
                ?.toRoomRecord()
        }

    override suspend fun listByUserId(
        userId: String,
        includeDeleted: Boolean,
    ): List<RoomRecord> =
        SqlExceptionMapper.runMapped {
            (RoomsTable innerJoin RoomMembersTable)
                .selectAll()
                .where {
                    val baseCondition =
                        (RoomMembersTable.userId eq userId) and
                            RoomMembersTable.deletedAtEpochMs.isNull()
                    if (includeDeleted) {
                        baseCondition
                    } else {
                        baseCondition and RoomsTable.deletedAtEpochMs.isNull()
                    }
                }.orderBy(RoomsTable.updatedAtEpochMs to SortOrder.DESC)
                .map { it.toRoomRecord() }
        }

    override suspend fun update(
        roomId: String,
        expectedVersion: Long,
        status: RoomState?,
        encryptedMetadata: EncryptedEnvelope?,
        isImmutable: Boolean?,
        updatedAtEpochMs: Long,
    ): RoomRecord? =
        SqlExceptionMapper.runMapped {
            val updated =
                RoomsTable.update({
                    (RoomsTable.id eq roomId) and
                        (RoomsTable.version eq expectedVersion) and
                        RoomsTable.deletedAtEpochMs.isNull()
                }) { row ->
                    if (status != null) row[RoomsTable.status] = status.name
                    if (encryptedMetadata != null) row[RoomsTable.encryptedMetadata] = json.encodeToString(encryptedMetadata)
                    if (isImmutable != null) row[RoomsTable.isImmutable] = isImmutable
                    row[RoomsTable.updatedAtEpochMs] = updatedAtEpochMs
                    row[RoomsTable.version] = expectedVersion + 1L
                }
            if (updated == 0) null else findById(roomId, includeDeleted = false)
        }

    override suspend fun softDelete(
        roomId: String,
        expectedVersion: Long,
        deletedAtEpochMs: Long,
        restoreCooldownUntilEpochMs: Long,
    ): RoomRecord? =
        SqlExceptionMapper.runMapped {
            val updated =
                RoomsTable.update({
                    (RoomsTable.id eq roomId) and
                        (RoomsTable.version eq expectedVersion) and
                        RoomsTable.deletedAtEpochMs.isNull()
                }) { row ->
                    row[RoomsTable.deletedAtEpochMs] = deletedAtEpochMs
                    row[RoomsTable.restoreCooldownUntilEpochMs] = restoreCooldownUntilEpochMs
                    row[RoomsTable.updatedAtEpochMs] = deletedAtEpochMs
                    row[RoomsTable.version] = expectedVersion + 1L
                }
            if (updated == 0) null else findById(roomId, includeDeleted = true)
        }

    override suspend fun restore(
        roomId: String,
        expectedVersion: Long,
        updatedAtEpochMs: Long,
    ): RoomRecord? =
        SqlExceptionMapper.runMapped {
            val updated =
                RoomsTable.update({
                    (RoomsTable.id eq roomId) and
                        (RoomsTable.version eq expectedVersion) and
                        RoomsTable.deletedAtEpochMs.isNotNull()
                }) { row ->
                    row[RoomsTable.deletedAtEpochMs] = null
                    row[RoomsTable.restoreCooldownUntilEpochMs] = null
                    row[RoomsTable.updatedAtEpochMs] = updatedAtEpochMs
                    row[RoomsTable.version] = expectedVersion + 1L
                }
            if (updated == 0) null else findById(roomId, includeDeleted = false)
        }

    override suspend fun incrementAndGetSequence(roomId: String): Long =
        SqlExceptionMapper.runMapped {
            val updated =
                RoomsTable.update({ RoomsTable.id eq roomId }) { row ->
                    row[currentSequence] = currentSequence + 1L
                }
            if (updated == 0) {
                throw BackendDomainException(
                    errorCode = ApiErrorCode.NOT_FOUND,
                    httpStatus = 404,
                    message = "Room not found.",
                )
            }
            RoomsTable
                .selectAll()
                .where { RoomsTable.id eq roomId }
                .single()[RoomsTable.currentSequence]
        }

    private fun ResultRow.toRoomRecord(): RoomRecord =
        RoomRecord(
            id = this[RoomsTable.id],
            lifecycleMode = RoomLifecycleMode.valueOf(this[RoomsTable.lifecycleMode]),
            ownerUserId = this[RoomsTable.ownerUserId],
            status = RoomState.valueOf(this[RoomsTable.status]),
            encryptedMetadata = json.decodeFromString(this[RoomsTable.encryptedMetadata]),
            isImmutable = this[RoomsTable.isImmutable],
            currentSequence = this[RoomsTable.currentSequence],
            expiresAtEpochMs = this[RoomsTable.expiresAtEpochMs],
            createdAtEpochMs = this[RoomsTable.createdAtEpochMs],
            updatedAtEpochMs = this[RoomsTable.updatedAtEpochMs],
            deletedAtEpochMs = this[RoomsTable.deletedAtEpochMs],
            restoreCooldownUntilEpochMs = this[RoomsTable.restoreCooldownUntilEpochMs],
            version = this[RoomsTable.version],
        )
}
