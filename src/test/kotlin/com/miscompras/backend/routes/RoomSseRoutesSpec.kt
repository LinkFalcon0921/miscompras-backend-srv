package com.miscompras.backend.routes

import com.miscompras.backend.application.services.DefaultRealtimePublisher
import com.miscompras.backend.application.services.DefaultRoomRealtimeService
import com.miscompras.backend.contracts.common.ClockProvider
import com.miscompras.backend.contracts.common.IdGenerator
import com.miscompras.backend.contracts.config.AppEnvironment
import com.miscompras.backend.contracts.config.JwtConfig
import com.miscompras.backend.contracts.config.PaginationLimitsConfig
import com.miscompras.backend.contracts.config.RateLimitConfig
import com.miscompras.backend.contracts.config.SseConfig
import com.miscompras.backend.contracts.domain.MemberRepository
import com.miscompras.backend.contracts.domain.RoomMemberRecord
import com.miscompras.backend.contracts.domain.RoomRecord
import com.miscompras.backend.contracts.domain.RoomRepository
import com.miscompras.backend.contracts.domain.TimelineEventRecord
import com.miscompras.backend.contracts.domain.TimelineService
import com.miscompras.backend.contracts.persistence.TransactionIsolation
import com.miscompras.backend.contracts.persistence.TransactionMode
import com.miscompras.backend.contracts.persistence.TransactionRunner
import com.miscompras.backend.contracts.persistence.TransactionScope
import com.miscompras.backend.errors.DefaultErrorHandlerChainFactory
import com.miscompras.backend.infrastructure.db.repositories.DefaultSqlExceptionMapper
import com.miscompras.backend.infrastructure.redis.DefaultCacheKeyBuilder
import com.miscompras.backend.infrastructure.redis.InMemoryRateLimitStore
import com.miscompras.backend.infrastructure.redis.InMemoryRoomEventBroadcaster
import com.miscompras.backend.infrastructure.security.DefaultJwtTokenService
import com.miscompras.backend.plugins.configureRateLimiting
import com.miscompras.backend.plugins.configureSecurity
import com.miscompras.backend.plugins.configureSerialization
import com.miscompras.backend.plugins.configureSse
import com.miscompras.backend.plugins.configureStatusPages
import com.miscompras.core.contracts.ApiHeaders
import com.miscompras.core.contracts.ApiQueryParams
import com.miscompras.core.contracts.RealtimeEventEnvelope
import com.miscompras.core.contracts.RealtimeHeartbeatPayload
import com.miscompras.core.contracts.RealtimeResyncRequiredPayload
import com.miscompras.core.contracts.SequencePageRequest
import com.miscompras.core.contracts.SequencePageResult
import com.miscompras.core.contracts.SseEventNames
import com.miscompras.core.models.DefaultEncryptionAlgorithms
import com.miscompras.core.models.EncryptedEnvelope
import com.miscompras.core.models.LiveOperationalRole
import com.miscompras.core.models.MemberPaymentStatus
import com.miscompras.core.models.MemberStatus
import com.miscompras.core.models.RoomLifecycleMode
import com.miscompras.core.models.RoomPermissionRole
import com.miscompras.core.models.RoomState
import com.miscompras.core.models.createCoreJson
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.ktor.client.plugins.sse.SSE
import io.ktor.client.plugins.sse.sse
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger

class RoomSseRoutesSpec :
    DescribeSpec({
        val json = createCoreJson()
        val fixedClock =
            object : ClockProvider {
                override fun nowEpochMillis(): Long = 1_750_000_000_000L

                override fun nowIsoUtc(): String = Instant.ofEpochMilli(nowEpochMillis()).toString()
            }
        val idSeq = AtomicInteger(1)
        val idGenerator =
            object : IdGenerator {
                override fun nextId(): String = "id-${idSeq.getAndIncrement()}"
            }
        val jwtService =
            DefaultJwtTokenService(
                config =
                    JwtConfig(
                        secret = "s".repeat(32),
                        issuer = "miscompras-test",
                        audience = "miscompras-api",
                    ),
                clockProvider = fixedClock,
                idGenerator = idGenerator,
            )
        val passThroughTx =
            object : TransactionRunner {
                override suspend fun <T> execute(
                    mode: TransactionMode,
                    isolation: TransactionIsolation,
                    block: TransactionScope.() -> T,
                ): T =
                    block(
                        object : TransactionScope {
                            override val mode: TransactionMode = mode
                            override val isolation: TransactionIsolation = isolation
                        },
                    )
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

        fun memberRecord(
            roomId: String,
            userId: String,
        ) = RoomMemberRecord(
            roomId = roomId,
            userId = userId,
            permissionRole = RoomPermissionRole.MEMBER,
            operationalRole = LiveOperationalRole.BUYER,
            paymentStatus = MemberPaymentStatus.PENDING,
            status = MemberStatus.ACTIVE,
            encryptedMemberKey = "enc-member-key",
            joinedAtEpochMs = 1_000L,
            updatedAtEpochMs = 1_000L,
        )

        fun roomRecord(
            roomId: String,
            currentSequence: Long,
        ) = RoomRecord(
            id = roomId,
            lifecycleMode = RoomLifecycleMode.PERMANENT,
            ownerUserId = "owner-1",
            status = RoomState.ACTIVE,
            encryptedMetadata = sampleEnvelope,
            currentSequence = currentSequence,
            createdAtEpochMs = 1_000L,
            updatedAtEpochMs = 1_000L,
        )

        fun timelineEvent(
            roomId: String,
            seq: Long,
            action: String = "CARD_CREATED",
        ) = TimelineEventRecord(
            id = "evt-$seq",
            roomId = roomId,
            actorUserId = "owner-1",
            sequenceNumber = seq,
            eventType = action,
            targetEntityId = "card-$seq",
            encryptedPayload = sampleEnvelope,
            occurredAtEpochMs = 1_750_000_000_000L + seq,
        )

        fun realtimeEnvelope(
            roomId: String,
            seq: Long,
            action: String = "CARD_CREATED",
        ) = RealtimeEventEnvelope(
            eventId = "evt-$seq",
            roomId = roomId,
            sequenceNumber = seq,
            action = action,
            encryptedPayload = sampleEnvelope,
            occurredAtEpochMs = 1_750_000_000_000L + seq,
        )

        describe("GET /v1/rooms/{roomId}/stream (SSE)") {
            it("blocks non-members with 403 JSON, deleted rooms with 404 JSON, and invalid cursors with 422 JSON before SSE headers") {
                val roomRepo = mockk<RoomRepository>()
                val memberRepo = mockk<MemberRepository>()
                val timelineService = mockk<TimelineService>()
                val keyBuilder = DefaultCacheKeyBuilder(keyPrefix = "mc", environment = AppEnvironment.LOCAL)
                val broadcaster = InMemoryRoomEventBroadcaster(keyBuilder)
                val realtimeService =
                    DefaultRoomRealtimeService(
                        transactionRunner = passThroughTx,
                        roomRepository = roomRepo,
                        memberRepository = memberRepo,
                        timelineService = timelineService,
                        roomEventBroadcaster = broadcaster,
                        sseConfig = SseConfig(heartbeatIntervalSeconds = 25L, replayPageLimit = 50),
                        clockProvider = fixedClock,
                    )

                every { memberRepo.findMember("room-1", "intruder-1") } returns null
                every { memberRepo.findMember("room-deleted", "member-1") } returns memberRecord("room-deleted", "member-1")
                every { roomRepo.findById("room-deleted", includeDeleted = false) } returns null

                val intruderToken = jwtService.generateToken("intruder-1")
                val memberToken = jwtService.generateToken("member-1")

                testApplication {
                    application {
                        configureSerialization()
                        configureStatusPages(DefaultErrorHandlerChainFactory(DefaultSqlExceptionMapper()).create())
                        configureRateLimiting(
                            rateLimitConfig = RateLimitConfig(),
                            rateLimitStore = InMemoryRateLimitStore(keyBuilder, fixedClock),
                        )
                        configureSecurity(jwtService)
                        configureSse()
                        routing {
                            roomSseRoutes(realtimeService)
                        }
                    }

                    val forbidden =
                        client.get("/v1/rooms/room-1/stream") {
                            header(HttpHeaders.Authorization, "Bearer $intruderToken")
                        }
                    forbidden.status shouldBe HttpStatusCode.Forbidden
                    forbidden.bodyAsText() shouldContain "FORBIDDEN"

                    val notFound =
                        client.get("/v1/rooms/room-deleted/stream") {
                            header(HttpHeaders.Authorization, "Bearer $memberToken")
                        }
                    notFound.status shouldBe HttpStatusCode.NotFound
                    notFound.bodyAsText() shouldContain "NOT_FOUND"

                    val invalidCursor =
                        client.get("/v1/rooms/room-1/stream?${ApiQueryParams.AFTER_SEQUENCE}=-5") {
                            header(HttpHeaders.Authorization, "Bearer $memberToken")
                        }
                    invalidCursor.status shouldBe HttpStatusCode.UnprocessableEntity
                }
            }

            it("replays ordered events prioritizing Last-Event-ID, deduplicates live events, and receives new live events") {
                val roomRepo = mockk<RoomRepository>()
                val memberRepo = mockk<MemberRepository>()
                val timelineService = mockk<TimelineService>()
                val keyBuilder = DefaultCacheKeyBuilder(keyPrefix = "mc", environment = AppEnvironment.LOCAL)
                val broadcaster = InMemoryRoomEventBroadcaster(keyBuilder)
                val publisher = DefaultRealtimePublisher(broadcaster)
                val realtimeService =
                    DefaultRoomRealtimeService(
                        transactionRunner = passThroughTx,
                        roomRepository = roomRepo,
                        memberRepository = memberRepo,
                        timelineService = timelineService,
                        roomEventBroadcaster = broadcaster,
                        sseConfig = SseConfig(heartbeatIntervalSeconds = 60L, replayPageLimit = 50),
                        clockProvider = fixedClock,
                    )

                every { memberRepo.findMember("room-1", "user-1") } returns memberRecord("room-1", "user-1")
                every { roomRepo.findById("room-1", includeDeleted = false) } returns roomRecord("room-1", currentSequence = 3L)
                coEvery { timelineService.getLatestSequence("room-1", "user-1") } returns 3L
                coEvery {
                    timelineService.listTimeline(
                        roomId = "room-1",
                        actorUserId = "user-1",
                        page = SequencePageRequest(afterSequence = 1L, limit = 50),
                        limits = any<PaginationLimitsConfig>(),
                    )
                } returns
                    SequencePageResult(
                        items = listOf(timelineEvent("room-1", 2L), timelineEvent("room-1", 3L)),
                        nextSequence = 3L,
                        hasMore = false,
                    )

                val token = jwtService.generateToken("user-1")

                testApplication {
                    application {
                        configureSerialization()
                        configureStatusPages(DefaultErrorHandlerChainFactory(DefaultSqlExceptionMapper()).create())
                        configureRateLimiting(
                            rateLimitConfig = RateLimitConfig(),
                            rateLimitStore = InMemoryRateLimitStore(keyBuilder, fixedClock),
                        )
                        configureSecurity(jwtService)
                        configureSse()
                        routing {
                            roomSseRoutes(realtimeService)
                        }
                    }

                    val sseClient = createClient { install(SSE) }
                    val publisherJob =
                        launch {
                            delay(150)
                            // seq=3 is a duplicate (must be ignored); seq=4 is a fresh live event
                            publisher.publishTimelineEvent(realtimeEnvelope("room-1", 3L))
                            publisher.publishTimelineEvent(realtimeEnvelope("room-1", 4L, action = "CARD_UPDATED"))
                            delay(100)
                            publisher.publishRoomDeleted("room-1", fixedClock.nowEpochMillis())
                        }

                    val received = mutableListOf<Pair<String?, RealtimeEventEnvelope>>()
                    withTimeout(5_000) {
                        sseClient.sse(
                            urlString = "/v1/rooms/room-1/stream?${ApiQueryParams.AFTER_SEQUENCE}=0",
                            request = {
                                header(HttpHeaders.Authorization, "Bearer $token")
                                // Last-Event-ID=1 must take precedence over query afterSequence=0
                                header(ApiHeaders.LAST_EVENT_ID, "1")
                            },
                        ) {
                            incoming.take(3).collect { event ->
                                event.event shouldBe SseEventNames.TIMELINE_EVENT
                                val decoded = json.decodeFromString<RealtimeEventEnvelope>(requireNotNull(event.data))
                                received += event.id to decoded
                            }
                        }
                    }
                    publisherJob.join()

                    received shouldHaveSize 3
                    received.map { it.first } shouldBe listOf("2", "3", "4")
                    received.map { it.second.sequenceNumber } shouldBe listOf(2L, 3L, 4L)
                    received.last().second.action shouldBe "CARD_UPDATED"
                }
            }

            it("emits resync_required when lag exceeds replayPageLimit, emits heartbeats, and closes on MemberRevoked") {
                val roomRepo = mockk<RoomRepository>()
                val memberRepo = mockk<MemberRepository>()
                val timelineService = mockk<TimelineService>()
                val keyBuilder = DefaultCacheKeyBuilder(keyPrefix = "mc", environment = AppEnvironment.LOCAL)
                val broadcaster = InMemoryRoomEventBroadcaster(keyBuilder)
                val publisher = DefaultRealtimePublisher(broadcaster)
                val realtimeService =
                    DefaultRoomRealtimeService(
                        transactionRunner = passThroughTx,
                        roomRepository = roomRepo,
                        memberRepository = memberRepo,
                        timelineService = timelineService,
                        roomEventBroadcaster = broadcaster,
                        sseConfig = SseConfig(heartbeatIntervalSeconds = 1L, replayPageLimit = 2),
                        clockProvider = fixedClock,
                    )

                every { memberRepo.findMember("room-2", "user-2") } returns memberRecord("room-2", "user-2")
                every { roomRepo.findById("room-2", includeDeleted = false) } returns roomRecord("room-2", currentSequence = 10L)
                coEvery { timelineService.getLatestSequence("room-2", "user-2") } returns 10L

                val token = jwtService.generateToken("user-2")

                testApplication {
                    application {
                        configureSerialization()
                        configureStatusPages(DefaultErrorHandlerChainFactory(DefaultSqlExceptionMapper()).create())
                        configureRateLimiting(
                            rateLimitConfig = RateLimitConfig(),
                            rateLimitStore = InMemoryRateLimitStore(keyBuilder, fixedClock),
                        )
                        configureSecurity(jwtService)
                        configureSse()
                        routing {
                            roomSseRoutes(realtimeService)
                        }
                    }

                    val sseClient = createClient { install(SSE) }
                    val revokerJob =
                        launch {
                            // Wait long enough for 1 heartbeat (1s) then revoke user-2 to verify active close
                            delay(1_300)
                            publisher.publishMemberRevoked(
                                roomId = "room-2",
                                revokedUserId = "user-2",
                                occurredAtEpochMs = fixedClock.nowEpochMillis(),
                            )
                        }

                    val events =
                        withTimeout(5_000) {
                            var collected = emptyList<Pair<String?, String?>>()
                            sseClient.sse(
                                urlString = "/v1/rooms/room-2/stream?${ApiQueryParams.AFTER_SEQUENCE}=0",
                                request = {
                                    header(HttpHeaders.Authorization, "Bearer $token")
                                },
                            ) {
                                collected = incoming.toList().map { it.event to it.data }
                            }
                            collected
                        }
                    revokerJob.join()

                    events.first().first shouldBe SseEventNames.RESYNC_REQUIRED
                    val resync = json.decodeFromString<RealtimeResyncRequiredPayload>(requireNotNull(events.first().second))
                    resync.roomId shouldBe "room-2"
                    resync.fromSequence shouldBe 0L
                    resync.latestSequence shouldBe 10L

                    val heartbeats = events.filter { it.first == SseEventNames.HEARTBEAT }
                    heartbeats.isNotEmpty() shouldBe true
                    val hbPayload = json.decodeFromString<RealtimeHeartbeatPayload>(requireNotNull(heartbeats.first().second))
                    hbPayload.serverTimeEpochMs shouldBe fixedClock.nowEpochMillis()
                }
            }
        }
    })
