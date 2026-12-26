package com.miscompras.backend.infrastructure.db.repositories

import com.miscompras.backend.contracts.domain.SettlementRecord
import com.miscompras.backend.contracts.domain.SettlementRepository
import com.miscompras.backend.infrastructure.db.tables.SettlementsTable
import com.miscompras.core.models.EncryptedEnvelope
import com.miscompras.core.models.MemberPaymentStatus
import com.miscompras.core.models.createCoreJson
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update

class DefaultSettlementRepository(
    private val sqlExceptionMapper: SqlExceptionMapper,
    private val json: Json = createCoreJson(),
) : SettlementRepository {
    override fun create(settlement: SettlementRecord): SettlementRecord =
        sqlExceptionMapper.runMapped {
            SettlementsTable.insert {
                it[id] = settlement.id
                it[roomId] = settlement.roomId
                it[payerUserId] = settlement.payerUserId
                it[payeeUserId] = settlement.payeeUserId
                it[paymentStatus] = settlement.paymentStatus.name
                it[encryptedSummary] = json.encodeToString(settlement.encryptedSummary)
                it[isImmutable] = settlement.isImmutable
                it[createdAtEpochMs] = settlement.createdAtEpochMs
                it[updatedAtEpochMs] = settlement.updatedAtEpochMs
                it[settledAtEpochMs] = settlement.settledAtEpochMs
                it[version] = settlement.version
            }
            settlement
        }

    override fun findById(
        roomId: String,
        settlementId: String,
    ): SettlementRecord? =
        sqlExceptionMapper.runMapped {
            SettlementsTable
                .selectAll()
                .where { (SettlementsTable.roomId eq roomId) and (SettlementsTable.id eq settlementId) }
                .singleOrNull()
                ?.toSettlementRecord()
        }

    override fun listByRoom(
        roomId: String,
        paymentStatus: MemberPaymentStatus?,
    ): List<SettlementRecord> =
        sqlExceptionMapper.runMapped {
            SettlementsTable
                .selectAll()
                .where {
                    if (paymentStatus == null) {
                        SettlementsTable.roomId eq roomId
                    } else {
                        (SettlementsTable.roomId eq roomId) and
                            (SettlementsTable.paymentStatus eq paymentStatus.name)
                    }
                }.orderBy(SettlementsTable.createdAtEpochMs to SortOrder.ASC)
                .map { it.toSettlementRecord() }
        }

    override fun update(
        roomId: String,
        settlementId: String,
        expectedVersion: Long,
        paymentStatus: MemberPaymentStatus?,
        encryptedSummary: EncryptedEnvelope?,
        isImmutable: Boolean?,
        settledAtEpochMs: Long?,
        updatedAtEpochMs: Long,
    ): SettlementRecord? =
        sqlExceptionMapper.runMapped {
            val updated =
                SettlementsTable.update({
                    (SettlementsTable.roomId eq roomId) and
                        (SettlementsTable.id eq settlementId) and
                        (SettlementsTable.version eq expectedVersion) and
                        (SettlementsTable.isImmutable eq false)
                }) { row ->
                    if (paymentStatus != null) row[SettlementsTable.paymentStatus] = paymentStatus.name
                    if (encryptedSummary != null) row[SettlementsTable.encryptedSummary] = json.encodeToString(encryptedSummary)
                    if (isImmutable != null) row[SettlementsTable.isImmutable] = isImmutable
                    if (settledAtEpochMs != null) row[SettlementsTable.settledAtEpochMs] = settledAtEpochMs
                    row[SettlementsTable.updatedAtEpochMs] = updatedAtEpochMs
                    row[SettlementsTable.version] = expectedVersion + 1L
                }
            if (updated == 0) null else findById(roomId, settlementId)
        }

    private fun ResultRow.toSettlementRecord(): SettlementRecord =
        SettlementRecord(
            id = this[SettlementsTable.id],
            roomId = this[SettlementsTable.roomId],
            payerUserId = this[SettlementsTable.payerUserId],
            payeeUserId = this[SettlementsTable.payeeUserId],
            paymentStatus = MemberPaymentStatus.valueOf(this[SettlementsTable.paymentStatus]),
            encryptedSummary = json.decodeFromString(this[SettlementsTable.encryptedSummary]),
            isImmutable = this[SettlementsTable.isImmutable],
            createdAtEpochMs = this[SettlementsTable.createdAtEpochMs],
            updatedAtEpochMs = this[SettlementsTable.updatedAtEpochMs],
            settledAtEpochMs = this[SettlementsTable.settledAtEpochMs],
            version = this[SettlementsTable.version],
        )
}
