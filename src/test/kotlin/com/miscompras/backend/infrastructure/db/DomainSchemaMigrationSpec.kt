package com.miscompras.backend.infrastructure.db

import com.miscompras.backend.contracts.config.DatabaseEngineConfig
import com.miscompras.backend.contracts.persistence.TransactionMode
import com.miscompras.backend.infrastructure.db.tables.CardsTable
import com.miscompras.backend.infrastructure.db.tables.RoomInvitesTable
import com.miscompras.backend.infrastructure.db.tables.RoomMembersTable
import com.miscompras.backend.infrastructure.db.tables.RoomsTable
import com.miscompras.backend.infrastructure.db.tables.SettlementsTable
import com.miscompras.backend.infrastructure.db.tables.TimelineEventsTable
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.ints.shouldBeGreaterThanOrEqual
import io.kotest.matchers.shouldBe
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.exceptions.ExposedSQLException
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.jetbrains.exposed.v1.jdbc.update
import java.nio.file.Files

class DomainSchemaMigrationSpec :
    DescribeSpec({
        suspend fun withTempTursoProvider(block: suspend (DefaultTursoDatabaseProvider) -> Unit) {
            val tempDir = Files.createTempDirectory("miscompras-v2-schema-test")
            val dbFile = tempDir.resolve("domain_schema.db").toAbsolutePath().toString()
            val config =
                DatabaseEngineConfig.Turso(
                    primaryUrl = "file:$dbFile",
                    maxPoolSize = 1,
                    enableWal = true,
                    enforceForeignKeys = true,
                    busyTimeoutMs = 5_000L,
                )
            val provider = DefaultTursoDatabaseProvider(config, ::DefaultFlywayMigrationRunner)
            try {
                provider.init()
                block(provider)
            } finally {
                provider.close()
                tempDir.toFile().deleteRecursively()
            }
        }

        suspend fun seedRoomAndMembers(
            provider: DefaultTursoDatabaseProvider,
            roomId: String = "room-001",
            ownerId: String = "user-owner",
            memberId: String = "user-member",
        ) {
            val now = 1_735_000_000_000L
            provider.execute(mode = TransactionMode.ReadWrite) {
                RoomsTable.insert {
                    it[id] = roomId
                    it[lifecycleMode] = "PERSISTENT"
                    it[ownerUserId] = ownerId
                    it[status] = "ACTIVE"
                    it[encryptedMetadata] = """{"v":1,"ct":"b3BhcXVlLXJvb20tbWV0YQ=="}"""
                    it[isImmutable] = false
                    it[currentSequence] = 0L
                    it[expiresAtEpochMs] = null
                    it[createdAtEpochMs] = now
                    it[updatedAtEpochMs] = now
                    it[deletedAtEpochMs] = null
                    it[restoreCooldownUntilEpochMs] = null
                    it[version] = 1L
                }

                listOf(ownerId to "OWNER", memberId to "EDITOR").forEach { (uid, role) ->
                    RoomMembersTable.insert {
                        it[RoomMembersTable.roomId] = roomId
                        it[userId] = uid
                        it[permissionRole] = role
                        it[operationalRole] = "SHOPPER"
                        it[paymentStatus] = "PENDING"
                        it[paymentProofBlobId] = null
                        it[status] = "ACTIVE"
                        it[encryptedMemberKey] = "enc-key-$uid"
                        it[joinedAtEpochMs] = now
                        it[updatedAtEpochMs] = now
                        it[deletedAtEpochMs] = null
                    }
                }
            }
        }

        describe("V2 domain schema migration and Exposed 1.6.2 DSL over real SQLite/Turso") {
            it("applies Flyway V1 -> V2 and creates all 6 domain tables with PRAGMA foreign_keys=1") {
                val tempDir = Files.createTempDirectory("miscompras-v2-tables-test")
                val dbFile = tempDir.resolve("tables.db").toAbsolutePath().toString()
                val provider =
                    DefaultTursoDatabaseProvider(
                        DatabaseEngineConfig.Turso(
                            primaryUrl = "file:$dbFile",
                            maxPoolSize = 1,
                            enableWal = true,
                            enforceForeignKeys = true,
                            busyTimeoutMs = 5_000L,
                        ),
                        ::DefaultFlywayMigrationRunner,
                    )
                try {
                    val report = provider.init()
                    report.migrationsApplied shouldBeGreaterThanOrEqual 3
                    report.currentSchemaVersion shouldBe "3"

                    val (fkEnabled, tables) =
                        provider.execute(mode = TransactionMode.ReadWrite) {
                            val tx = TransactionManager.current()
                            val fk = tx.exec("PRAGMA foreign_keys;") { rs -> if (rs.next()) rs.getInt(1) else 0 } ?: 0
                            val tableNames = mutableListOf<String>()
                            tx.exec("SELECT name FROM sqlite_master WHERE type = 'table';") { rs ->
                                while (rs.next()) {
                                    tableNames += rs.getString(1)
                                }
                            }
                            fk to tableNames
                        }

                    fkEnabled shouldBe 1
                    tables.shouldContainAll(
                        "rooms",
                        "room_members",
                        "room_invites",
                        "cards",
                        "timeline_events",
                        "settlements",
                    )
                } finally {
                    provider.close()
                    tempDir.toFile().deleteRecursively()
                }
            }

            it("rejects inserts into child tables when room_id does not exist (FK constraint)") {
                withTempTursoProvider { provider ->
                    val now = 1_735_000_000_000L
                    val missingRoom = "room-does-not-exist"

                    shouldThrow<ExposedSQLException> {
                        provider.execute(mode = TransactionMode.ReadWrite) {
                            RoomMembersTable.insert {
                                it[roomId] = missingRoom
                                it[userId] = "u-1"
                                it[permissionRole] = "OWNER"
                                it[operationalRole] = "SHOPPER"
                                it[paymentStatus] = "PENDING"
                                it[status] = "ACTIVE"
                                it[encryptedMemberKey] = "enc-key"
                                it[joinedAtEpochMs] = now
                                it[updatedAtEpochMs] = now
                            }
                        }
                    }

                    shouldThrow<ExposedSQLException> {
                        provider.execute(mode = TransactionMode.ReadWrite) {
                            RoomInvitesTable.insert {
                                it[id] = "inv-1"
                                it[roomId] = missingRoom
                                it[createdByUserId] = "u-1"
                                it[tokenHash] = "hash-1"
                                it[maxUses] = 5
                                it[currentUses] = 0
                                it[expiresAtEpochMs] = now + 60_000L
                                it[createdAtEpochMs] = now
                            }
                        }
                    }

                    shouldThrow<ExposedSQLException> {
                        provider.execute(mode = TransactionMode.ReadWrite) {
                            CardsTable.insert {
                                it[id] = "card-1"
                                it[roomId] = missingRoom
                                it[createdByUserId] = "u-1"
                                it[encryptedEnvelope] = "opaque-envelope"
                                it[envelopeByteSize] = 15
                                it[schemaVersion] = 1
                                it[createdAtEpochMs] = now
                                it[updatedAtEpochMs] = now
                                it[version] = 1L
                            }
                        }
                    }

                    shouldThrow<ExposedSQLException> {
                        provider.execute(mode = TransactionMode.ReadWrite) {
                            TimelineEventsTable.insert {
                                it[id] = "ev-1"
                                it[roomId] = missingRoom
                                it[actorUserId] = "u-1"
                                it[sequenceNumber] = 1L
                                it[eventType] = "CARD_CREATED"
                                it[encryptedPayload] = "opaque-event"
                                it[occurredAtEpochMs] = now
                            }
                        }
                    }

                    shouldThrow<ExposedSQLException> {
                        provider.execute(mode = TransactionMode.ReadWrite) {
                            SettlementsTable.insert {
                                it[id] = "set-1"
                                it[roomId] = missingRoom
                                it[payerUserId] = "u-1"
                                it[payeeUserId] = "u-2"
                                it[paymentStatus] = "PENDING"
                                it[encryptedSummary] = "opaque-summary"
                                it[createdAtEpochMs] = now
                                it[updatedAtEpochMs] = now
                                it[version] = 1L
                            }
                        }
                    }
                }
            }

            it("enforces composite anti-IDOR FKs rejecting non-members of an existing room") {
                withTempTursoProvider { provider ->
                    seedRoomAndMembers(provider)
                    val now = 1_735_000_000_000L
                    val outsider = "user-outsider"

                    shouldThrow<ExposedSQLException> {
                        provider.execute(mode = TransactionMode.ReadWrite) {
                            CardsTable.insert {
                                it[id] = "card-idor"
                                it[roomId] = "room-001"
                                it[createdByUserId] = outsider
                                it[encryptedEnvelope] = "opaque"
                                it[envelopeByteSize] = 6
                                it[schemaVersion] = 1
                                it[createdAtEpochMs] = now
                                it[updatedAtEpochMs] = now
                                it[version] = 1L
                            }
                        }
                    }

                    shouldThrow<ExposedSQLException> {
                        provider.execute(mode = TransactionMode.ReadWrite) {
                            RoomInvitesTable.insert {
                                it[id] = "inv-idor"
                                it[roomId] = "room-001"
                                it[createdByUserId] = outsider
                                it[tokenHash] = "hash-idor"
                                it[maxUses] = 3
                                it[currentUses] = 0
                                it[expiresAtEpochMs] = now + 60_000L
                                it[createdAtEpochMs] = now
                            }
                        }
                    }

                    shouldThrow<ExposedSQLException> {
                        provider.execute(mode = TransactionMode.ReadWrite) {
                            TimelineEventsTable.insert {
                                it[id] = "ev-idor"
                                it[roomId] = "room-001"
                                it[actorUserId] = outsider
                                it[sequenceNumber] = 1L
                                it[eventType] = "CARD_CREATED"
                                it[encryptedPayload] = "opaque"
                                it[occurredAtEpochMs] = now
                            }
                        }
                    }

                    shouldThrow<ExposedSQLException> {
                        provider.execute(mode = TransactionMode.ReadWrite) {
                            SettlementsTable.insert {
                                it[id] = "set-idor"
                                it[roomId] = "room-001"
                                it[payerUserId] = "user-owner"
                                it[payeeUserId] = outsider
                                it[paymentStatus] = "PENDING"
                                it[encryptedSummary] = "opaque"
                                it[createdAtEpochMs] = now
                                it[updatedAtEpochMs] = now
                                it[version] = 1L
                            }
                        }
                    }
                }
            }

            it("supports full Exposed 1.6.2 CRUD, soft deletes, ON DELETE RESTRICT, unique token_hash and opaque envelopes") {
                withTempTursoProvider { provider ->
                    seedRoomAndMembers(provider)
                    val now = 1_735_000_000_000L
                    val opaqueEnvelope = """{"schemaVersion":2,"alg":"AES-256-GCM","ciphertext":"ZW5jcnlwdGVk"}"""

                    provider.execute(mode = TransactionMode.ReadWrite) {
                        RoomInvitesTable.insert {
                            it[id] = "inv-001"
                            it[roomId] = "room-001"
                            it[createdByUserId] = "user-owner"
                            it[tokenHash] = "sha256:abcdef0123456789"
                            it[maxUses] = 5
                            it[currentUses] = 1
                            it[expiresAtEpochMs] = now + 3_600_000L
                            it[createdAtEpochMs] = now
                        }

                        CardsTable.insert {
                            it[id] = "card-001"
                            it[roomId] = "room-001"
                            it[createdByUserId] = "user-owner"
                            it[encryptedEnvelope] = opaqueEnvelope
                            it[envelopeByteSize] = opaqueEnvelope.toByteArray().size
                            it[schemaVersion] = 2
                            it[isImmutable] = false
                            it[createdAtEpochMs] = now
                            it[updatedAtEpochMs] = now
                            it[version] = 1L
                        }

                        TimelineEventsTable.insert {
                            it[id] = "ev-001"
                            it[roomId] = "room-001"
                            it[actorUserId] = "user-owner"
                            it[sequenceNumber] = 1L
                            it[eventType] = "CARD_CREATED"
                            it[targetEntityId] = "card-001"
                            it[encryptedPayload] = "opaque-timeline-payload"
                            it[occurredAtEpochMs] = now
                        }

                        SettlementsTable.insert {
                            it[id] = "set-001"
                            it[roomId] = "room-001"
                            it[payerUserId] = "user-member"
                            it[payeeUserId] = "user-owner"
                            it[paymentStatus] = "PENDING"
                            it[encryptedSummary] = "opaque-settlement-summary"
                            it[isImmutable] = false
                            it[createdAtEpochMs] = now
                            it[updatedAtEpochMs] = now
                            it[version] = 1L
                        }
                    }

                    // Verify opaque persistence and soft-delete with restore cooldown (no physical delete)
                    val deletedAt = now + 10_000L
                    val cooldownUntil = deletedAt + 86_400_000L
                    provider.execute(mode = TransactionMode.ReadWrite) {
                        CardsTable.update({ CardsTable.id eq "card-001" }) {
                            it[deletedAtEpochMs] = deletedAt
                            it[restoreCooldownUntilEpochMs] = cooldownUntil
                            it[updatedAtEpochMs] = deletedAt
                            it[version] = 2L
                        }
                        RoomsTable.update({ RoomsTable.id eq "room-001" }) {
                            it[deletedAtEpochMs] = deletedAt
                            it[restoreCooldownUntilEpochMs] = cooldownUntil
                            it[updatedAtEpochMs] = deletedAt
                            it[version] = 2L
                        }
                    }

                    val (cardRow, roomRow) =
                        provider.execute(mode = TransactionMode.ReadWrite) {
                            val card = CardsTable.selectAll().where { CardsTable.id eq "card-001" }.single()
                            val room = RoomsTable.selectAll().where { RoomsTable.id eq "room-001" }.single()
                            card to room
                        }

                    cardRow[CardsTable.encryptedEnvelope] shouldBe opaqueEnvelope
                    cardRow[CardsTable.envelopeByteSize] shouldBe opaqueEnvelope.toByteArray().size
                    cardRow[CardsTable.schemaVersion] shouldBe 2
                    cardRow[CardsTable.version] shouldBe 2L
                    cardRow[CardsTable.deletedAtEpochMs] shouldBe deletedAt
                    cardRow[CardsTable.restoreCooldownUntilEpochMs] shouldBe cooldownUntil

                    roomRow[RoomsTable.deletedAtEpochMs] shouldBe deletedAt
                    roomRow[RoomsTable.restoreCooldownUntilEpochMs] shouldBe cooldownUntil
                    roomRow[RoomsTable.version] shouldBe 2L

                    // Uniqueness of token_hash in room_invites
                    shouldThrow<ExposedSQLException> {
                        provider.execute(mode = TransactionMode.ReadWrite) {
                            RoomInvitesTable.insert {
                                it[id] = "inv-002"
                                it[roomId] = "room-001"
                                it[createdByUserId] = "user-owner"
                                it[tokenHash] = "sha256:abcdef0123456789"
                                it[maxUses] = 2
                                it[currentUses] = 0
                                it[expiresAtEpochMs] = now + 3_600_000L
                                it[createdAtEpochMs] = now
                            }
                        }
                    }

                    // ON DELETE RESTRICT on rooms with associated settlements/children
                    shouldThrow<ExposedSQLException> {
                        provider.execute(mode = TransactionMode.ReadWrite) {
                            RoomsTable.deleteWhere { RoomsTable.id eq "room-001" }
                        }
                    }
                }
            }

            it("enforces portable numeric and relational CHECK invariants across tables") {
                withTempTursoProvider { provider ->
                    seedRoomAndMembers(provider)
                    val now = 1_735_000_000_000L

                    // settlements: payer_user_id <> payee_user_id
                    shouldThrow<ExposedSQLException> {
                        provider.execute(mode = TransactionMode.ReadWrite) {
                            SettlementsTable.insert {
                                it[id] = "set-self"
                                it[roomId] = "room-001"
                                it[payerUserId] = "user-owner"
                                it[payeeUserId] = "user-owner"
                                it[paymentStatus] = "PENDING"
                                it[encryptedSummary] = "opaque"
                                it[createdAtEpochMs] = now
                                it[updatedAtEpochMs] = now
                                it[version] = 1L
                            }
                        }
                    }

                    // room_invites: current_uses <= max_uses
                    shouldThrow<ExposedSQLException> {
                        provider.execute(mode = TransactionMode.ReadWrite) {
                            RoomInvitesTable.insert {
                                it[id] = "inv-overused"
                                it[roomId] = "room-001"
                                it[createdByUserId] = "user-owner"
                                it[tokenHash] = "hash-overused"
                                it[maxUses] = 2
                                it[currentUses] = 3
                                it[expiresAtEpochMs] = now + 60_000L
                                it[createdAtEpochMs] = now
                            }
                        }
                    }

                    // room_invites: expires_at_epoch_ms > created_at_epoch_ms
                    shouldThrow<ExposedSQLException> {
                        provider.execute(mode = TransactionMode.ReadWrite) {
                            RoomInvitesTable.insert {
                                it[id] = "inv-expired"
                                it[roomId] = "room-001"
                                it[createdByUserId] = "user-owner"
                                it[tokenHash] = "hash-expired"
                                it[maxUses] = 2
                                it[currentUses] = 0
                                it[expiresAtEpochMs] = now
                                it[createdAtEpochMs] = now
                            }
                        }
                    }

                    // cards: envelope_byte_size > 0
                    shouldThrow<ExposedSQLException> {
                        provider.execute(mode = TransactionMode.ReadWrite) {
                            CardsTable.insert {
                                it[id] = "card-empty"
                                it[roomId] = "room-001"
                                it[createdByUserId] = "user-owner"
                                it[encryptedEnvelope] = ""
                                it[envelopeByteSize] = 0
                                it[schemaVersion] = 1
                                it[createdAtEpochMs] = now
                                it[updatedAtEpochMs] = now
                                it[version] = 1L
                            }
                        }
                    }

                    // rooms: expires_at_epoch_ms > created_at_epoch_ms
                    shouldThrow<ExposedSQLException> {
                        provider.execute(mode = TransactionMode.ReadWrite) {
                            RoomsTable.insert {
                                it[id] = "room-bad-exp"
                                it[lifecycleMode] = "EPHEMERAL"
                                it[ownerUserId] = "user-owner"
                                it[status] = "ACTIVE"
                                it[encryptedMetadata] = "opaque"
                                it[expiresAtEpochMs] = now - 1L
                                it[createdAtEpochMs] = now
                                it[updatedAtEpochMs] = now
                                it[version] = 1L
                            }
                        }
                    }
                }
            }
        }
    })
