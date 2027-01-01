package com.miscompras.backend.routes

import com.miscompras.backend.application.services.DefaultAnonymousSessionSseMonitor
import com.miscompras.backend.contracts.auth.AnonymousSessionCleanupJob
import com.miscompras.backend.contracts.auth.AnonymousSessionRequest
import com.miscompras.backend.contracts.auth.AuthSessionResponse
import com.miscompras.backend.contracts.auth.RefreshTokenRequest
import com.miscompras.backend.contracts.common.ClockProvider
import com.miscompras.backend.contracts.config.AnonymousAuthConfig
import com.miscompras.backend.contracts.config.AppConfig
import com.miscompras.backend.contracts.config.AppEnvironment
import com.miscompras.backend.contracts.config.CorsConfig
import com.miscompras.backend.contracts.config.DatabaseEngineConfig
import com.miscompras.backend.contracts.config.FeatureFlagKeys
import com.miscompras.backend.contracts.config.JwtConfig
import com.miscompras.backend.contracts.config.RateLimitConfig
import com.miscompras.backend.contracts.config.RedisConfig
import com.miscompras.backend.contracts.domain.RoomRepository
import com.miscompras.backend.contracts.persistence.TransactionMode
import com.miscompras.backend.contracts.persistence.TransactionRunner
import com.miscompras.backend.contracts.realtime.CardEditLockService
import com.miscompras.backend.contracts.realtime.SessionExpiringSoonSsePayload
import com.miscompras.backend.contracts.security.AuthenticatedPrincipalPayload
import com.miscompras.backend.module
import com.miscompras.core.contracts.ApiRoutes
import com.miscompras.core.contracts.CreateRoomRequest
import com.miscompras.core.contracts.RoomResponse
import com.miscompras.core.contracts.StandardErrorResponse
import com.miscompras.core.models.DefaultEncryptionAlgorithms
import com.miscompras.core.models.EncryptedEnvelope
import com.miscompras.core.models.RoomLifecycleMode
import com.miscompras.core.models.RoomState
import com.miscompras.core.models.createCoreJson
import io.kotest.core.spec.style.DescribeSpec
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
import kotlinx.coroutines.delay
import org.koin.dsl.module
import org.koin.ktor.ext.get
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicLong

class AnonymousSessionExpirationFlowSpec :
    DescribeSpec({
        val json = createCoreJson()
        val jwtSecret = "anonymous-expiry-flow-secret-32-bytes!!"

        fun buildConfig(dbPath: String): AppConfig =
            AppConfig(
                environment = AppEnvironment.LOCAL,
                port = 8080,
                logLevel = "INFO",
                database = DatabaseEngineConfig.Turso(primaryUrl = "jdbc:sqlite:$dbPath", maxPoolSize = 1),
                redis = RedisConfig(enabled = false),
                jwt =
                    JwtConfig(
                        secret = jwtSecret,
                        issuer = "miscompras-test",
                        audience = "miscompras-mobile",
                        expirationSeconds = 3_600L,
                    ),
                cors = CorsConfig(allowedOrigins = listOf("*")),
                rateLimit = RateLimitConfig(authRequestsPerMinute = 100),
                anonymousAuth = AnonymousAuthConfig(ttlHours = 1L, deviceHashPepper = "test-pepper"),
                featureFlags =
                    mapOf(
                        FeatureFlagKeys.RATE_LIMIT_ENABLED.propertyKey.lowercase() to true,
                        FeatureFlagKeys.AUTH_ANONYMOUS_ENABLED.propertyKey.lowercase() to true,
                        FeatureFlagKeys.SSE_REALTIME_ENABLED.propertyKey.lowercase() to true,
                    ),
            )

        fun sampleEnvelope() =
            EncryptedEnvelope(
                keyVersion = 1,
                algorithm = DefaultEncryptionAlgorithms.AES_256_GCM,
                nonce = "nonce-exp-flow",
                ciphertext = "cipher-exp-flow",
                byteLength = 32,
                schemaVersion = 1,
            )

        describe("Anonymous session expiration E2E flow (SQLite)") {
            it(
                "emits session_expiring_soon, closes SSE & releases lock on TTL, " +
                    "returns 401 ANONYMOUS_SESSION_EXPIRED, and archives solo room",
            ) {
                val tempDb = Files.createTempFile("anon-exp-flow-", ".db").toAbsolutePath().toString()
                val nowMs = AtomicLong(1_700_000_000_000L)
                lateinit var lockServiceRef: CardEditLockService
                lateinit var cleanupJobRef: AnonymousSessionCleanupJob
                lateinit var roomRepoRef: RoomRepository
                lateinit var txRunnerRef: TransactionRunner

                val overrides =
                    module {
                        single<ClockProvider> {
                            object : ClockProvider {
                                override fun nowEpochMillis(): Long = nowMs.get()

                                override fun nowIsoUtc(): String = "2026-12-27T00:00:00Z"
                            }
                        }
                        single<DefaultAnonymousSessionSseMonitor> {
                            DefaultAnonymousSessionSseMonitor(
                                ttlPolicy = get(),
                                clockProvider = get(),
                                warningLeadHours = 1,
                                delayFn = {
                                    delay(50L)
                                    nowMs.set(1_700_000_000_000L + 3_600_000L)
                                },
                            )
                        }
                    }

                testApplication {
                    application {
                        module(
                            appConfig = buildConfig(tempDb),
                            overrideModules = listOf(overrides),
                            initializeInfrastructure = true,
                        )
                        lockServiceRef = get()
                        cleanupJobRef = get()
                        roomRepoRef = get()
                        txRunnerRef = get()
                    }

                    // 1. Create anonymous session (1h TTL)
                    val createResp =
                        client.post("/v1/auth/anonymous") {
                            contentType(ContentType.Application.Json)
                            setBody(
                                json.encodeToString(
                                    AnonymousSessionRequest.serializer(),
                                    AnonymousSessionRequest(deviceInstallationId = "device-exp-e2e-01"),
                                ),
                            )
                        }
                    createResp.status shouldBe HttpStatusCode.OK
                    val session = json.decodeFromString(AuthSessionResponse.serializer(), createResp.bodyAsText())

                    // 2. Create solo room with anonymous user
                    val roomResp =
                        client.post(ApiRoutes.ROOMS) {
                            contentType(ContentType.Application.Json)
                            header(HttpHeaders.Authorization, "Bearer ${session.accessToken}")
                            header("Idempotency-Key", "idem-exp-room-1")
                            setBody(
                                json.encodeToString(
                                    CreateRoomRequest.serializer(),
                                    CreateRoomRequest(
                                        lifecycleMode = RoomLifecycleMode.PERMANENT,
                                        encryptedMetadata = sampleEnvelope(),
                                        ownerEncryptedMemberKey = "enc-owner-key",
                                    ),
                                ),
                            )
                        }
                    roomResp.status shouldBe HttpStatusCode.Created
                    val room = json.decodeFromString(RoomResponse.serializer(), roomResp.bodyAsText()).room

                    // Acquire a card edit lock for the anonymous user
                    lockServiceRef.acquireLock(roomId = room.id, cardId = "card-lock-1", actorUserId = session.userId)

                    // 3. Connect SSE inside final hour -> receives session_expiring_soon once, then closes at TTL & releases lock
                    val sseClient = createClient { install(SSE) }
                    val warningPayloads = mutableListOf<SessionExpiringSoonSsePayload>()
                    sseClient.sse(
                        urlString = "/v1/rooms/${room.id}/stream",
                        request = {
                            header(HttpHeaders.Authorization, "Bearer ${session.accessToken}")
                        },
                    ) {
                        incoming.collect { event ->
                            if (event.event == "session_expiring_soon" && event.data != null) {
                                warningPayloads +=
                                    json.decodeFromString(
                                        SessionExpiringSoonSsePayload.serializer(),
                                        event.data!!,
                                    )
                            }
                        }
                    }

                    warningPayloads.size shouldBe 1
                    warningPayloads.single().expiresAt shouldBe session.expiresAt
                    lockServiceRef.getActiveLock(room.id, "card-lock-1") shouldBe null

                    // 4. Subsequent REST call after expiry returns 401 ANONYMOUS_SESSION_EXPIRED
                    val expiredRest =
                        client.get(ApiRoutes.ROOMS) {
                            header(HttpHeaders.Authorization, "Bearer ${session.accessToken}")
                        }
                    expiredRest.status shouldBe HttpStatusCode.Unauthorized
                    json.decodeFromString(StandardErrorResponse.serializer(), expiredRest.bodyAsText()).code shouldBe
                        AuthenticatedPrincipalPayload.ERROR_CODE_ANONYMOUS_SESSION_EXPIRED

                    // 5. Refresh after expiry returns 401 ANONYMOUS_SESSION_EXPIRED
                    val expiredRefresh =
                        client.post("/v1/auth/refresh") {
                            contentType(ContentType.Application.Json)
                            setBody(
                                json.encodeToString(
                                    RefreshTokenRequest.serializer(),
                                    RefreshTokenRequest(refreshToken = session.refreshToken),
                                ),
                            )
                        }
                    expiredRefresh.status shouldBe HttpStatusCode.Unauthorized
                    json.decodeFromString(StandardErrorResponse.serializer(), expiredRefresh.bodyAsText()).code shouldBe
                        AuthenticatedPrincipalPayload.ERROR_CODE_ANONYMOUS_SESSION_EXPIRED

                    // 6. Cleanup job archives solo-creator room to RoomState.ARCHIVED
                    cleanupJobRef.runCleanupOnce() shouldBe 1
                    val archivedRoom =
                        txRunnerRef.execute(TransactionMode.ReadOnlyReplica()) {
                            roomRepoRef.findById(room.id, includeDeleted = false)
                        }
                    archivedRoom?.status shouldBe RoomState.ARCHIVED
                }
            }
        }
    })
