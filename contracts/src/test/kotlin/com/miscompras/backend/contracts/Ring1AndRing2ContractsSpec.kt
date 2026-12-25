package com.miscompras.backend.contracts

import com.miscompras.backend.contracts.config.DatabaseEngine
import com.miscompras.backend.contracts.config.PaginationLimitsConfig
import com.miscompras.backend.contracts.domain.CardRecord
import com.miscompras.backend.contracts.domain.CreateCardCommand
import com.miscompras.backend.contracts.domain.CreateInviteCommand
import com.miscompras.backend.contracts.domain.CreateRoomCommand
import com.miscompras.backend.contracts.domain.CreateSettlementCommand
import com.miscompras.backend.contracts.domain.CreatedInviteResult
import com.miscompras.backend.contracts.domain.IdempotencyAcquireResult
import com.miscompras.backend.contracts.domain.IdempotencyRecord
import com.miscompras.backend.contracts.domain.IdempotencyState
import com.miscompras.backend.contracts.domain.IdempotencyStore
import com.miscompras.backend.contracts.domain.RedeemInviteCommand
import com.miscompras.backend.contracts.domain.RedeemedInviteResult
import com.miscompras.backend.contracts.domain.RoomInviteRecord
import com.miscompras.backend.contracts.domain.RoomMemberRecord
import com.miscompras.backend.contracts.domain.RoomRecord
import com.miscompras.backend.contracts.domain.SettlementRecord
import com.miscompras.backend.contracts.domain.TimelineEventRecord
import com.miscompras.backend.contracts.domain.TimelineRepository
import com.miscompras.backend.contracts.domain.UpdateCardCommand
import com.miscompras.backend.contracts.domain.UpdateRoomCommand
import com.miscompras.backend.contracts.domain.UpdateSettlementCommand
import com.miscompras.backend.contracts.domain.requireWithin
import com.miscompras.backend.contracts.health.AggregatedHealthReport
import com.miscompras.backend.contracts.health.ComponentHealth
import com.miscompras.backend.contracts.health.HealthCheckPort
import com.miscompras.backend.contracts.health.HealthStatus
import com.miscompras.backend.contracts.persistence.DatabaseProvider
import com.miscompras.backend.contracts.persistence.MigrationReport
import com.miscompras.backend.contracts.persistence.MigrationRunner
import com.miscompras.core.contracts.ApiErrorCode
import com.miscompras.core.contracts.SequencePageRequest
import com.miscompras.core.contracts.SequencePageResult
import com.miscompras.core.models.DefaultEncryptionAlgorithms
import com.miscompras.core.models.EncryptedEnvelope
import com.miscompras.core.models.LiveOperationalRole
import com.miscompras.core.models.MemberPaymentStatus
import com.miscompras.core.models.MemberStatus
import com.miscompras.core.models.RoomLifecycleMode
import com.miscompras.core.models.RoomPermissionRole
import com.miscompras.core.models.RoomState
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf

class Ring1AndRing2ContractsSpec :
    DescribeSpec({
        describe("Ring 1 persistence and health ports") {
            it("models DatabaseProvider, MigrationRunner and AggregatedHealthReport cleanly") {
                val runner =
                    object : MigrationRunner {
                        override fun migrate(engine: DatabaseEngine): MigrationReport =
                            MigrationReport(engine = engine.value, migrationsApplied = 2, currentSchemaVersion = "2")
                    }
                val provider =
                    object : DatabaseProvider {
                        private var initialized = false
                        override val engine: DatabaseEngine = DatabaseEngine.TURSO_LIBSQL
                        override val componentName: String = engine.value

                        override fun init(): MigrationReport {
                            initialized = true
                            return runner.migrate(engine)
                        }

                        override fun isInitialized(): Boolean = initialized

                        override suspend fun checkHealth(): ComponentHealth =
                            ComponentHealth(componentName, HealthStatus.Healthy, latencyMs = 2L)

                        override fun close() {
                            initialized = false
                        }
                    }

                provider.isInitialized().shouldBeFalse()
                provider.init().engine shouldBe "turso"
                provider.isInitialized().shouldBeTrue()
                provider.isHealthy().shouldBeTrue()
                provider.close()
                provider.isInitialized().shouldBeFalse()

                val healthPort =
                    object : HealthCheckPort {
                        override suspend fun checkReadiness(): AggregatedHealthReport =
                            AggregatedHealthReport(
                                status = HealthStatus.Healthy,
                                components = listOf(ComponentHealth("turso", HealthStatus.Healthy)),
                            )
                    }
                healthPort.checkLiveness() shouldBe HealthStatus.Healthy
                healthPort.checkReadiness().isReady.shouldBeTrue()
            }
        }

        describe("Ring 2 idempotency and cursor-paginated timeline contracts") {
            it("validates IdempotencyRecord invariants and replay/conflict semantics") {
                val record =
                    IdempotencyRecord(
                        idempotencyKey = "idem-1",
                        actorId = "user-1",
                        routeKey = "POST:/v1/rooms",
                        requestHash = "sha256-abc",
                        responseStatus = 201,
                        responseBodyJson = """{"room_id":"r1"}""",
                        createdAtEpochMs = 1_000L,
                        expiresAtEpochMs = 86_400_000L,
                    )

                shouldThrow<IllegalArgumentException> { record.copy(idempotencyKey = " ") }
                shouldThrow<IllegalArgumentException> { record.copy(expiresAtEpochMs = 999L) }

                val store =
                    object : IdempotencyStore {
                        private val data = mutableMapOf<String, IdempotencyRecord>()

                        override suspend fun acquire(
                            idempotencyKey: String,
                            actorId: String,
                            routeKey: String,
                            requestHash: String,
                            ownerToken: String,
                            inProgressTtlSeconds: Long,
                        ): IdempotencyAcquireResult {
                            val key = "$actorId:$idempotencyKey"
                            val existing = data[key]
                            if (existing == null) {
                                data[key] =
                                    IdempotencyRecord(
                                        idempotencyKey = idempotencyKey,
                                        actorId = actorId,
                                        routeKey = routeKey,
                                        requestHash = requestHash,
                                        state = IdempotencyState.IN_PROGRESS,
                                        ownerToken = ownerToken,
                                        responseStatus = 0,
                                        responseBodyJson = "",
                                        createdAtEpochMs = 1_000L,
                                        expiresAtEpochMs = 1_000L + inProgressTtlSeconds * 1_000L,
                                    )
                                return IdempotencyAcquireResult.Acquired(ownerToken)
                            }
                            if (existing.requestHash != requestHash) {
                                return IdempotencyAcquireResult.PayloadConflict()
                            }
                            return when (existing.state) {
                                IdempotencyState.IN_PROGRESS -> IdempotencyAcquireResult.InProgress(retryAfterSeconds = 5L)
                                IdempotencyState.COMPLETED -> IdempotencyAcquireResult.Completed(existing)
                            }
                        }

                        override suspend fun complete(
                            idempotencyKey: String,
                            actorId: String,
                            routeKey: String,
                            ownerToken: String,
                            record: IdempotencyRecord,
                            completedTtlSeconds: Long,
                        ): Boolean {
                            val key = "$actorId:$idempotencyKey"
                            val existing = data[key] ?: return false
                            if (existing.ownerToken != ownerToken) return false
                            data[key] = record
                            return true
                        }

                        override suspend fun release(
                            idempotencyKey: String,
                            actorId: String,
                            routeKey: String,
                            ownerToken: String,
                        ): Boolean {
                            val key = "$actorId:$idempotencyKey"
                            val existing = data[key] ?: return false
                            if (existing.ownerToken != ownerToken) return false
                            data.remove(key)
                            return true
                        }

                        override suspend fun find(
                            idempotencyKey: String,
                            actorId: String,
                            routeKey: String,
                        ): IdempotencyRecord? = data["$actorId:$idempotencyKey"]
                    }

                store
                    .acquire("idem-1", "user-1", "POST:/v1/rooms", "sha256-abc", "tok-1", 60L)
                    .shouldBeInstanceOf<IdempotencyAcquireResult.Acquired>()
                store
                    .acquire("idem-1", "user-1", "POST:/v1/rooms", "sha256-abc", "tok-2", 60L)
                    .shouldBeInstanceOf<IdempotencyAcquireResult.InProgress>()
                    .errorCode shouldBe ApiErrorCode.IDEMPOTENCY_IN_PROGRESS
                store.complete("idem-1", "user-1", "POST:/v1/rooms", "tok-1", record, 86_400L) shouldBe true
                val replay =
                    store
                        .acquire("idem-1", "user-1", "POST:/v1/rooms", "sha256-abc", "tok-3", 60L)
                        .shouldBeInstanceOf<IdempotencyAcquireResult.Completed>()
                replay.record shouldBe record
                val conflict =
                    store
                        .acquire("idem-1", "user-1", "POST:/v1/rooms", "sha256-different", "tok-4", 60L)
                        .shouldBeInstanceOf<IdempotencyAcquireResult.PayloadConflict>()
                conflict.errorCode shouldBe ApiErrorCode.IDEMPOTENCY_CONFLICT
            }

            it("enforces PaginationLimitsConfig cap and monotonic cursor paging on TimelineRepository") {
                val strictLimits = PaginationLimitsConfig(defaultPageSize = 2, maxPageSize = 3)
                shouldThrow<IllegalArgumentException> {
                    SequencePageRequest(afterSequence = null, limit = 4).requireWithin(strictLimits)
                }
                shouldThrow<IllegalArgumentException> {
                    SequencePageRequest(afterSequence = -1L, limit = 2)
                }
                shouldThrow<IllegalArgumentException> {
                    SequencePageRequest(afterSequence = 0L, limit = 0)
                }

                val inMemoryTimeline =
                    object : TimelineRepository {
                        private val entries = mutableListOf<TimelineEventRecord>()

                        override suspend fun append(event: TimelineEventRecord): TimelineEventRecord {
                            entries += event
                            return event
                        }

                        override suspend fun listByRoom(
                            roomId: String,
                            page: SequencePageRequest,
                            limits: PaginationLimitsConfig,
                        ): SequencePageResult<TimelineEventRecord> {
                            page.requireWithin(limits)
                            val afterSeq = page.afterSequence
                            val filtered =
                                entries
                                    .filter { entry ->
                                        entry.roomId == roomId &&
                                            (afterSeq == null || entry.sequenceNumber > afterSeq)
                                    }.sortedBy { it.sequenceNumber }
                            val slice = filtered.take(page.limit)
                            val hasMore = filtered.size > page.limit
                            return SequencePageResult(
                                items = slice,
                                nextSequence = slice.lastOrNull()?.sequenceNumber,
                                hasMore = hasMore,
                            )
                        }

                        override suspend fun latestSequence(roomId: String): Long =
                            entries.filter { it.roomId == roomId }.maxOfOrNull { it.sequenceNumber } ?: 0L
                    }

                val sampleEnvelope =
                    EncryptedEnvelope(
                        keyVersion = 1,
                        algorithm = DefaultEncryptionAlgorithms.AES_256_GCM,
                        nonce = "nonce-1",
                        ciphertext = "cipher-1",
                        byteLength = 32,
                        schemaVersion = 1,
                    )

                repeat(5) { idx ->
                    val seq = (idx + 1).toLong()
                    inMemoryTimeline.append(
                        TimelineEventRecord(
                            id = "ev-$seq",
                            roomId = "room-1",
                            actorUserId = "user-1",
                            sequenceNumber = seq,
                            eventType = "CARD_ADDED",
                            targetEntityId = "card-$seq",
                            encryptedPayload = sampleEnvelope,
                            occurredAtEpochMs = 1_700_000_000_000L + seq,
                        ),
                    )
                }

                inMemoryTimeline.latestSequence("room-1") shouldBe 5L
                val page1 = inMemoryTimeline.listByRoom("room-1", SequencePageRequest(afterSequence = null, limit = 3), strictLimits)
                page1.items shouldHaveSize 3
                page1.nextSequence shouldBe 3L
                page1.hasMore.shouldBeTrue()

                val page2 = inMemoryTimeline.listByRoom("room-1", SequencePageRequest(afterSequence = 3L, limit = 3), strictLimits)
                page2.items shouldHaveSize 2
                page2.nextSequence shouldBe 5L
                page2.hasMore.shouldBeFalse()
            }

            it("constructs pure V2 persistence records and domain service commands cleanly") {
                val env =
                    EncryptedEnvelope(
                        keyVersion = 1,
                        algorithm = DefaultEncryptionAlgorithms.AES_256_GCM,
                        nonce = "n1",
                        ciphertext = "c1",
                        byteLength = 40,
                        schemaVersion = 1,
                    )
                val room =
                    RoomRecord(
                        id = "r1",
                        lifecycleMode = RoomLifecycleMode.PERMANENT,
                        ownerUserId = "u1",
                        status = RoomState.ACTIVE,
                        encryptedMetadata = env,
                        createdAtEpochMs = 1L,
                        updatedAtEpochMs = 1L,
                    )
                val member =
                    RoomMemberRecord(
                        roomId = "r1",
                        userId = "u1",
                        permissionRole = RoomPermissionRole.OWNER,
                        operationalRole = LiveOperationalRole.BUYER,
                        paymentStatus = MemberPaymentStatus.PENDING,
                        encryptedMemberKey = "enc-key",
                        joinedAtEpochMs = 1L,
                        updatedAtEpochMs = 1L,
                    )
                val invite =
                    RoomInviteRecord(
                        id = "inv1",
                        roomId = "r1",
                        createdByUserId = "u1",
                        tokenHash = "sha256-hash",
                        maxUses = 1,
                        expiresAtEpochMs = 100L,
                        createdAtEpochMs = 1L,
                    )
                val card =
                    CardRecord(
                        id = "c1",
                        roomId = "r1",
                        createdByUserId = "u1",
                        encryptedEnvelope = env,
                        createdAtEpochMs = 1L,
                        updatedAtEpochMs = 1L,
                    )
                val settlement =
                    SettlementRecord(
                        id = "s1",
                        roomId = "r1",
                        payerUserId = "u2",
                        payeeUserId = "u1",
                        paymentStatus = MemberPaymentStatus.PENDING,
                        encryptedSummary = env,
                        createdAtEpochMs = 1L,
                        updatedAtEpochMs = 1L,
                    )

                room.version shouldBe 1L
                member.status shouldBe MemberStatus.ACTIVE
                card.envelopeByteSize shouldBe 40
                settlement.isImmutable.shouldBeFalse()

                CreateRoomCommand("u1", RoomLifecycleMode.PERMANENT, env, "k1").actorUserId shouldBe "u1"
                UpdateRoomCommand("r1", "u1", 1L, RoomState.CHECKOUT).expectedVersion shouldBe 1L
                CreateInviteCommand("r1", "u1").ttlSeconds shouldBe CreateInviteCommand.DEFAULT_TTL_SECONDS
                CreatedInviteResult(invite, "raw-token").rawToken shouldBe "raw-token"
                RedeemInviteCommand("raw-token", "u2", "k2", env).actorUserId shouldBe "u2"
                RedeemedInviteResult(invite, member).member.userId shouldBe "u1"
                CreateCardCommand("r1", "u1", env).roomId shouldBe "r1"
                UpdateCardCommand("r1", "c1", "u1", 1L, env).cardId shouldBe "c1"
                CreateSettlementCommand("r1", "u1", "u2", "u1", env).payerUserId shouldBe "u2"
                UpdateSettlementCommand("r1", "s1", "u1", 1L, MemberPaymentStatus.PAID).settlementId shouldBe "s1"
            }
        }
    })
