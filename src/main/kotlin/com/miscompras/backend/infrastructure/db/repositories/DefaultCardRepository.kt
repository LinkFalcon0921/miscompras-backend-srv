package com.miscompras.backend.infrastructure.db.repositories

import com.miscompras.backend.contracts.domain.CardRecord
import com.miscompras.backend.contracts.domain.CardRepository
import com.miscompras.backend.infrastructure.db.tables.CardsTable
import com.miscompras.core.models.EncryptedEnvelope
import com.miscompras.core.models.createCoreJson
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update

class DefaultCardRepository(
    private val sqlExceptionMapper: SqlExceptionMapper,
    private val json: Json = createCoreJson(),
) : CardRepository {
    override fun create(card: CardRecord): CardRecord =
        sqlExceptionMapper.runMapped {
            CardsTable.insert {
                it[id] = card.id
                it[roomId] = card.roomId
                it[createdByUserId] = card.createdByUserId
                it[encryptedEnvelope] = json.encodeToString(card.encryptedEnvelope)
                it[envelopeByteSize] = card.envelopeByteSize
                it[schemaVersion] = card.schemaVersion
                it[isImmutable] = card.isImmutable
                it[createdAtEpochMs] = card.createdAtEpochMs
                it[updatedAtEpochMs] = card.updatedAtEpochMs
                it[deletedAtEpochMs] = card.deletedAtEpochMs
                it[restoreCooldownUntilEpochMs] = card.restoreCooldownUntilEpochMs
                it[version] = card.version
            }
            card
        }

    override fun findById(
        roomId: String,
        cardId: String,
        includeDeleted: Boolean,
    ): CardRecord? =
        sqlExceptionMapper.runMapped {
            CardsTable
                .selectAll()
                .where {
                    val base = (CardsTable.roomId eq roomId) and (CardsTable.id eq cardId)
                    if (includeDeleted) base else base and CardsTable.deletedAtEpochMs.isNull()
                }.singleOrNull()
                ?.toCardRecord()
        }

    override fun listByRoom(
        roomId: String,
        includeDeleted: Boolean,
    ): List<CardRecord> =
        sqlExceptionMapper.runMapped {
            CardsTable
                .selectAll()
                .where {
                    if (includeDeleted) {
                        CardsTable.roomId eq roomId
                    } else {
                        (CardsTable.roomId eq roomId) and CardsTable.deletedAtEpochMs.isNull()
                    }
                }.orderBy(CardsTable.createdAtEpochMs to SortOrder.ASC)
                .map { it.toCardRecord() }
        }

    override fun update(
        roomId: String,
        cardId: String,
        expectedVersion: Long,
        encryptedEnvelope: EncryptedEnvelope,
        updatedAtEpochMs: Long,
    ): CardRecord? =
        sqlExceptionMapper.runMapped {
            val updated =
                CardsTable.update({
                    (CardsTable.roomId eq roomId) and
                        (CardsTable.id eq cardId) and
                        (CardsTable.version eq expectedVersion) and
                        CardsTable.deletedAtEpochMs.isNull()
                }) { row ->
                    row[CardsTable.encryptedEnvelope] = json.encodeToString(encryptedEnvelope)
                    row[CardsTable.envelopeByteSize] = encryptedEnvelope.byteLength
                    row[CardsTable.schemaVersion] = encryptedEnvelope.schemaVersion
                    row[CardsTable.updatedAtEpochMs] = updatedAtEpochMs
                    row[CardsTable.version] = expectedVersion + 1L
                }
            if (updated == 0) null else findById(roomId, cardId, includeDeleted = false)
        }

    override fun softDelete(
        roomId: String,
        cardId: String,
        expectedVersion: Long,
        deletedAtEpochMs: Long,
        restoreCooldownUntilEpochMs: Long,
    ): CardRecord? =
        sqlExceptionMapper.runMapped {
            val updated =
                CardsTable.update({
                    (CardsTable.roomId eq roomId) and
                        (CardsTable.id eq cardId) and
                        (CardsTable.version eq expectedVersion) and
                        CardsTable.deletedAtEpochMs.isNull()
                }) { row ->
                    row[CardsTable.deletedAtEpochMs] = deletedAtEpochMs
                    row[CardsTable.restoreCooldownUntilEpochMs] = restoreCooldownUntilEpochMs
                    row[CardsTable.updatedAtEpochMs] = deletedAtEpochMs
                    row[CardsTable.version] = expectedVersion + 1L
                }
            if (updated == 0) null else findById(roomId, cardId, includeDeleted = true)
        }

    override fun restore(
        roomId: String,
        cardId: String,
        expectedVersion: Long,
        updatedAtEpochMs: Long,
    ): CardRecord? =
        sqlExceptionMapper.runMapped {
            val updated =
                CardsTable.update({
                    (CardsTable.roomId eq roomId) and
                        (CardsTable.id eq cardId) and
                        (CardsTable.version eq expectedVersion) and
                        CardsTable.deletedAtEpochMs.isNotNull()
                }) { row ->
                    row[CardsTable.deletedAtEpochMs] = null
                    row[CardsTable.restoreCooldownUntilEpochMs] = null
                    row[CardsTable.updatedAtEpochMs] = updatedAtEpochMs
                    row[CardsTable.version] = expectedVersion + 1L
                }
            if (updated == 0) null else findById(roomId, cardId, includeDeleted = false)
        }

    private fun ResultRow.toCardRecord(): CardRecord =
        CardRecord(
            id = this[CardsTable.id],
            roomId = this[CardsTable.roomId],
            createdByUserId = this[CardsTable.createdByUserId],
            encryptedEnvelope = json.decodeFromString(this[CardsTable.encryptedEnvelope]),
            envelopeByteSize = this[CardsTable.envelopeByteSize],
            schemaVersion = this[CardsTable.schemaVersion],
            isImmutable = this[CardsTable.isImmutable],
            createdAtEpochMs = this[CardsTable.createdAtEpochMs],
            updatedAtEpochMs = this[CardsTable.updatedAtEpochMs],
            deletedAtEpochMs = this[CardsTable.deletedAtEpochMs],
            restoreCooldownUntilEpochMs = this[CardsTable.restoreCooldownUntilEpochMs],
            version = this[CardsTable.version],
        )
}
