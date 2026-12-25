package com.miscompras.backend.integration

import com.miscompras.backend.contracts.common.ClockProvider
import com.miscompras.backend.contracts.common.IdGenerator
import com.miscompras.backend.contracts.config.AppConfig
import com.miscompras.backend.contracts.config.AppEnvironment
import com.miscompras.backend.contracts.config.BackendFeatureFlag
import com.miscompras.backend.contracts.config.CorsConfig
import com.miscompras.backend.contracts.config.DatabaseEngineConfig
import com.miscompras.backend.contracts.config.JwtConfig
import com.miscompras.backend.contracts.config.PaginationLimitsConfig
import com.miscompras.backend.contracts.config.RateLimitConfig
import com.miscompras.backend.contracts.config.RedisConfig
import com.miscompras.backend.contracts.config.SseConfig
import com.miscompras.backend.infrastructure.security.DefaultJwtTokenService
import com.miscompras.backend.integration.IntegrationContainersSupport.valkeyUri
import com.miscompras.backend.module
import com.miscompras.core.contracts.ApiHeaders
import com.miscompras.core.contracts.ApiQueryParams
import com.miscompras.core.contracts.ApiRoutes
import com.miscompras.core.contracts.CreateCardPayloadRequest
import com.miscompras.core.contracts.CreateInviteRequest
import com.miscompras.core.contracts.CreateRoomRequest
import com.miscompras.core.contracts.CreatedInviteResponse
import com.miscompras.core.contracts.RealtimeEventEnvelope
import com.miscompras.core.contracts.RedeemInviteRequest
import com.miscompras.core.contracts.RoomResponse
import com.miscompras.core.contracts.SequencePageResult
import com.miscompras.core.contracts.SseEventNames
import com.miscompras.core.contracts.domain.EnvelopePolicyConfig
import com.miscompras.core.models.DefaultEncryptionAlgorithms
import com.miscompras.core.models.EncryptedEnvelope
import com.miscompras.core.models.RoomLifecycleMode
import com.miscompras.core.models.TimelineEventDto
import com.miscompras.core.models.createCoreJson
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.ktor.client.plugins.sse.SSE
import io.ktor.client.plugins.sse.sse
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger

class PostgresAndE2eRestSseIntegrationSpec :
    DescribeSpec({
        val json = createCoreJson()
        val postgres = IntegrationContainersSupport.createPostgresContainer()
        val valkey = IntegrationContainersSupport.createValkeyContainer()
        val jwtSecret = "phase-3-3-e2e-postgres-valkey-secret-32+"

        fun sampleEnvelope(tag: String) =
            EncryptedEnvelope(
                keyVersion = 1,
                algorithm = DefaultEncryptionAlgorithms.AES_256_GCM,
                nonce = "nonce-$tag",
                ciphertext = "cipher-$tag",
                byteLength = 32,
                schemaVersion = 1,
            )

        beforeSpec {
            postgres.start()
            valkey.start()
        }

        afterSpec {
            valkey.stop()
            postgres.stop()
        }

        describe("End-to-End Ktor BFF on PostgreSQL 17 + Valkey 9.2.2") {
            it("passes /health/ready, streams live SSE via Valkey, replays timeline, and handles concurrent mutations") {
                val appConfig =
                    AppConfig(
                        environment = AppEnvironment.DEV,
                        port = 8080,
                        logLevel = "INFO",
                        database =
                            DatabaseEngineConfig.Postgres(
                                primaryUrl = postgres.jdbcUrl,
                                user = postgres.username,
                                password = postgres.password,
                                maxPoolSize = 10,
                            ),
                        redis =
                            RedisConfig(
                                enabled = true,
                                uri = valkey.valkeyUri(),
                            ),
                        jwt =
                            JwtConfig(
                                secret = jwtSecret,
                                issuer = "miscompras-e2e",
                                audience = "miscompras-api",
                                expirationSeconds = 3_600L,
                            ),
                        cors = CorsConfig(listOf("http://localhost:3000")),
                        rateLimit =
                            RateLimitConfig(
                                defaultRequestsPerMinute = 200,
                                authRequestsPerMinute = 20,
                                mutationsRequestsPerMinute = 200,
                                publicBootstrapRequestsPerMinute = 60,
                            ),
                        envelopePolicy = EnvelopePolicyConfig(maxPayloadBytes = 8_192, maxMediaBlobBytes = 1_048_576L),
                        pagination = PaginationLimitsConfig(defaultPageSize = 50, maxPageSize = 100, maxOfflineMutationsBatch = 50),
                        sse = SseConfig(heartbeatIntervalSeconds = 1L, replayPageLimit = 50),
                        featureFlags =
                            mapOf(
                                BackendFeatureFlag.RATE_LIMITING_ENABLED.wireKey to true,
                                BackendFeatureFlag.CACHE_ENABLED.wireKey to true,
                                BackendFeatureFlag.SSE_REALTIME_ENABLED.wireKey to true,
                            ),
                    )

                val clock =
                    object : ClockProvider {
                        override fun nowEpochMillis(): Long = System.currentTimeMillis()

                        override fun nowIsoUtc(): String = Instant.now().toString()
                    }
                val idGen =
                    object : IdGenerator {
                        private val seq = AtomicInteger(1)

                        override fun nextId(): String = "e2e-${seq.getAndIncrement()}"
                    }
                val tokenService = DefaultJwtTokenService(appConfig.jwt, clock, idGen)
                val ownerToken = tokenService.generateToken(userId = "e2e-owner")
                val memberToken = tokenService.generateToken(userId = "e2e-member")

                testApplication {
                    application {
                        module(appConfig = appConfig, initializeInfrastructure = true)
                    }

                    // 1. /health/ready -> 200 OK (PostgreSQL + Valkey healthy)
                    val readyRes = client.get("/health/ready")
                    readyRes.status shouldBe HttpStatusCode.OK

                    // 2. POST /v1/rooms
                    val createRoomRes =
                        client.post(ApiRoutes.ROOMS) {
                            header(HttpHeaders.Authorization, "Bearer $ownerToken")
                            header(ApiHeaders.IDEMPOTENCY_KEY, "e2e-room-1")
                            contentType(ContentType.Application.Json)
                            setBody(
                                json.encodeToString(
                                    CreateRoomRequest(
                                        lifecycleMode = RoomLifecycleMode.PERMANENT,
                                        encryptedMetadata = sampleEnvelope("e2e-room"),
                                        ownerEncryptedMemberKey = "owner-key-e2e",
                                    ),
                                ),
                            )
                        }
                    createRoomRes.status shouldBe HttpStatusCode.Created
                    val roomId = json.decodeFromString<RoomResponse>(createRoomRes.bodyAsText()).room.id

                    // 3. POST /v1/rooms/{roomId}/invites -> POST /v1/invites/redeem
                    val inviteRes =
                        client.post("/v1/rooms/$roomId/invites") {
                            header(HttpHeaders.Authorization, "Bearer $ownerToken")
                            header(ApiHeaders.IDEMPOTENCY_KEY, "e2e-invite-1")
                            contentType(ContentType.Application.Json)
                            setBody(json.encodeToString(CreateInviteRequest(maxUses = 2, ttlSeconds = 3600L)))
                        }
                    inviteRes.status shouldBe HttpStatusCode.Created
                    val rawToken = json.decodeFromString<CreatedInviteResponse>(inviteRes.bodyAsText()).rawToken

                    val redeemRes =
                        client.post(ApiRoutes.INVITE_REDEEM) {
                            header(HttpHeaders.Authorization, "Bearer $memberToken")
                            header(ApiHeaders.IDEMPOTENCY_KEY, "e2e-redeem-1")
                            contentType(ContentType.Application.Json)
                            setBody(
                                json.encodeToString(
                                    RedeemInviteRequest(
                                        rawToken = rawToken,
                                        encryptedMemberKey = "member-key-e2e",
                                        timelineEventPayload = sampleEnvelope("member-joined"),
                                    ),
                                ),
                            )
                        }
                    redeemRes.status shouldBe HttpStatusCode.OK

                    // 4. Open SSE stream for member, wait for live handshake/heartbeat, then create a card
                    val sseClient = createClient { install(SSE) }
                    val sseReady = CompletableDeferred<Unit>()
                    val liveEventDeferred =
                        async {
                            withTimeout(15_000L) {
                                var received: RealtimeEventEnvelope? = null
                                sseClient.sse(
                                    urlString = "/v1/rooms/$roomId/stream",
                                    request = {
                                        header(HttpHeaders.Authorization, "Bearer $memberToken")
                                    },
                                ) {
                                    val event =
                                        incoming.first { frame ->
                                            if (frame.event == SseEventNames.HEARTBEAT && !sseReady.isCompleted) {
                                                sseReady.complete(Unit)
                                            }
                                            frame.event == SseEventNames.TIMELINE_EVENT
                                        }
                                    received = json.decodeFromString<RealtimeEventEnvelope>(requireNotNull(event.data))
                                }
                                requireNotNull(received)
                            }
                        }

                    withTimeout(10_000L) { sseReady.await() }
                    val createCardRes =
                        client.post("/v1/rooms/$roomId/cards") {
                            header(HttpHeaders.Authorization, "Bearer $ownerToken")
                            header(ApiHeaders.IDEMPOTENCY_KEY, "e2e-card-live-1")
                            contentType(ContentType.Application.Json)
                            setBody(json.encodeToString(CreateCardPayloadRequest(sampleEnvelope("live-card"))))
                        }
                    createCardRes.status shouldBe HttpStatusCode.Created

                    val liveEnvelope = liveEventDeferred.await()
                    liveEnvelope.roomId shouldBe roomId
                    liveEnvelope.action shouldBe "CARD_CREATED"

                    // 5. Concurrent card creation on the same room (validates READ COMMITTED on rooms.current_sequence)
                    val concurrentStatuses =
                        (1..5)
                            .map { idx ->
                                async {
                                    client
                                        .post("/v1/rooms/$roomId/cards") {
                                            header(HttpHeaders.Authorization, "Bearer $ownerToken")
                                            header(ApiHeaders.IDEMPOTENCY_KEY, "e2e-concurrent-card-$idx")
                                            contentType(ContentType.Application.Json)
                                            setBody(json.encodeToString(CreateCardPayloadRequest(sampleEnvelope("conc-$idx"))))
                                        }.status
                                }
                            }.awaitAll()
                    concurrentStatuses.forEach { it shouldBe HttpStatusCode.Created }

                    // 6. Verify replay via GET /v1/rooms/{roomId}/timeline
                    val timelineRes =
                        client.get("/v1/rooms/$roomId/timeline?${ApiQueryParams.AFTER_SEQUENCE}=0&${ApiQueryParams.LIMIT}=50") {
                            header(HttpHeaders.Authorization, "Bearer $memberToken")
                        }
                    timelineRes.status shouldBe HttpStatusCode.OK
                    val timeline = json.decodeFromString<SequencePageResult<TimelineEventDto>>(timelineRes.bodyAsText())
                    // 1 room created + 1 member joined + 1 live card + 5 concurrent cards = 8 events
                    timeline.items shouldHaveSize 8
                    timeline.items.map { it.sequenceNumber } shouldBe (1L..8L).toList()
                }
            }
        }
    })
