package com.miscompras.backend.contracts

import com.miscompras.backend.contracts.config.DatabaseEngine
import com.miscompras.backend.contracts.config.PaginationLimitsConfig
import com.miscompras.backend.contracts.domain.IdempotencyCheckResult
import com.miscompras.backend.contracts.domain.IdempotencyRecord
import com.miscompras.backend.contracts.domain.IdempotencyStore
import com.miscompras.backend.contracts.domain.TimelineRepository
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
import com.miscompras.core.models.TimelineEntryDto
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

                        override suspend fun check(
                            idempotencyKey: String,
                            actorId: String,
                            routeKey: String,
                            requestHash: String,
                        ): IdempotencyCheckResult {
                            val existing = data["$actorId:$routeKey:$idempotencyKey"] ?: return IdempotencyCheckResult.Proceed
                            return if (existing.requestHash == requestHash) {
                                IdempotencyCheckResult.Replay(existing)
                            } else {
                                IdempotencyCheckResult.PayloadConflict()
                            }
                        }

                        override suspend fun save(record: IdempotencyRecord) {
                            data["${record.actorId}:${record.routeKey}:${record.idempotencyKey}"] = record
                        }
                    }

                store.check("idem-1", "user-1", "POST:/v1/rooms", "sha256-abc") shouldBe IdempotencyCheckResult.Proceed
                store.save(record)
                val replay =
                    store
                        .check("idem-1", "user-1", "POST:/v1/rooms", "sha256-abc")
                        .shouldBeInstanceOf<IdempotencyCheckResult.Replay>()
                replay.record shouldBe record
                val conflict =
                    store
                        .check("idem-1", "user-1", "POST:/v1/rooms", "sha256-different")
                        .shouldBeInstanceOf<IdempotencyCheckResult.PayloadConflict>()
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
                        private val entries = mutableListOf<TimelineEntryDto>()

                        override suspend fun append(entry: TimelineEntryDto): TimelineEntryDto {
                            entries += entry
                            return entry
                        }

                        override suspend fun listByRoom(
                            roomId: String,
                            page: SequencePageRequest,
                            limits: PaginationLimitsConfig,
                        ): SequencePageResult<TimelineEntryDto> {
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

                repeat(5) { idx ->
                    val seq = (idx + 1).toLong()
                    inMemoryTimeline.append(
                        TimelineEntryDto(
                            eventId = "ev-$seq",
                            roomId = "room-1",
                            sequenceNumber = seq,
                            idempotencyKey = "idem-$seq",
                            actorId = "user-1",
                            action = "CARD_ADDED",
                            timestampUtc = "2026-12-24T12:00:0${idx}Z",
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
        }
    })
