package com.miscompras.backend.routes

import com.miscompras.backend.config.DefaultEnvConfigLoader
import com.miscompras.backend.contracts.auth.AnonymousSessionRequest
import com.miscompras.backend.contracts.auth.AuthLogoutResponse
import com.miscompras.backend.contracts.auth.AuthSessionResponse
import com.miscompras.backend.contracts.auth.RefreshTokenRequest
import com.miscompras.backend.contracts.common.ClockProvider
import com.miscompras.backend.contracts.config.AnonymousAuthConfig
import com.miscompras.backend.contracts.config.AppConfig
import com.miscompras.backend.contracts.config.AppEnvironment
import com.miscompras.backend.contracts.config.ConfigValidationException
import com.miscompras.backend.contracts.config.CorsConfig
import com.miscompras.backend.contracts.config.DatabaseEngineConfig
import com.miscompras.backend.contracts.config.FeatureFlagKeys
import com.miscompras.backend.contracts.config.JwtConfig
import com.miscompras.backend.contracts.config.RateLimitConfig
import com.miscompras.backend.contracts.config.RedisConfig
import com.miscompras.backend.module
import com.miscompras.core.contracts.ApiRoutes
import com.miscompras.core.contracts.CreateRoomRequest
import com.miscompras.core.contracts.StandardErrorResponse
import com.miscompras.core.models.DefaultEncryptionAlgorithms
import com.miscompras.core.models.EncryptedEnvelope
import com.miscompras.core.models.RoomLifecycleMode
import com.miscompras.core.models.createCoreJson
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import org.koin.dsl.module
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicLong

class AnonymousAuthRoutesSpec :
    DescribeSpec({
        val json = createCoreJson()
        val jwtSecret = "anonymous-auth-test-secret-key-32-bytes!!"

        fun buildTestConfig(
            dbPath: String,
            anonymousEnabled: Boolean = true,
            ttlHours: Long = 72L,
        ): AppConfig =
            AppConfig(
                environment = AppEnvironment.LOCAL,
                port = 8080,
                logLevel = "INFO",
                database =
                    DatabaseEngineConfig.Turso(
                        primaryUrl = "jdbc:sqlite:$dbPath",
                        maxPoolSize = 1,
                    ),
                redis = RedisConfig(enabled = false),
                jwt =
                    JwtConfig(
                        secret = jwtSecret,
                        issuer = "miscompras-test",
                        audience = "miscompras-mobile",
                    ),
                cors = CorsConfig(allowedOrigins = listOf("*")),
                rateLimit = RateLimitConfig(authRequestsPerMinute = 100),
                anonymousAuth =
                    AnonymousAuthConfig(
                        ttlHours = ttlHours,
                        deviceHashPepper = "test-pepper-secret",
                    ),
                featureFlags =
                    mapOf(
                        FeatureFlagKeys.RATE_LIMIT_ENABLED.propertyKey.lowercase() to true,
                        FeatureFlagKeys.AUTH_ANONYMOUS_ENABLED.propertyKey.lowercase() to anonymousEnabled,
                    ),
            )

        fun sampleEnvelope() =
            EncryptedEnvelope(
                keyVersion = 1,
                algorithm = DefaultEncryptionAlgorithms.AES_256_GCM,
                nonce = "nonce-anon-room",
                ciphertext = "cipher-anon-room",
                byteLength = 32,
                schemaVersion = 1,
            )

        describe("ANON_ACCOUNT_TTL_HOURS fail-fast config validation") {
            fun baseEnv(ttlValue: String): Map<String, String> =
                mapOf(
                    "APP_ENV" to "local",
                    "PORT" to "8080",
                    "DATABASE_ENGINE" to "sqlite",
                    "DATABASE_URL" to "jdbc:sqlite::memory:",
                    "JWT_MODE" to "hmac",
                    "JWT_SECRET" to jwtSecret,
                    "JWT_ISSUER" to "miscompras-test",
                    "JWT_AUDIENCE" to "miscompras-mobile",
                    "CORS_ALLOWED_ORIGINS" to "*",
                    "ANON_ACCOUNT_TTL_HOURS" to ttlValue,
                )

            it("rejects TTL > 72 and TTL <= 0 with ConfigValidationException") {
                shouldThrow<ConfigValidationException> {
                    DefaultEnvConfigLoader { key -> baseEnv("73")[key] }.load()
                }
                shouldThrow<ConfigValidationException> {
                    DefaultEnvConfigLoader { key -> baseEnv("0")[key] }.load()
                }
                shouldThrow<ConfigValidationException> {
                    DefaultEnvConfigLoader { key -> baseEnv("-12")[key] }.load()
                }

                val valid = DefaultEnvConfigLoader { key -> baseEnv("48")[key] }.load()
                valid.anonymousAuth.ttlHours shouldBe 48L
            }
        }

        describe("Anonymous auth end-to-end SQLite flow") {
            it("creates and idempotently resumes session, accesses protected routes, rotates refresh, and rejects after logout") {
                val tempDb = Files.createTempFile("anon-auth-flow-", ".db").toAbsolutePath().toString()
                val nowMs = AtomicLong(1_700_000_000_000L)
                val clockOverride =
                    module {
                        single<ClockProvider> {
                            object : ClockProvider {
                                override fun nowEpochMillis(): Long = nowMs.get()

                                override fun nowIsoUtc(): String = "2026-12-27T00:00:00Z"
                            }
                        }
                    }

                testApplication {
                    application {
                        module(
                            appConfig = buildTestConfig(dbPath = tempDb, anonymousEnabled = true, ttlHours = 72L),
                            overrideModules = listOf(clockOverride),
                            initializeInfrastructure = true,
                        )
                    }

                    val deviceId = "device-install-secret-001"
                    val createReq = AnonymousSessionRequest(deviceInstallationId = deviceId)
                    createReq.toString() shouldNotContain deviceId

                    // 1. Create anonymous session
                    val createResp =
                        client.post("/v1/auth/anonymous") {
                            contentType(ContentType.Application.Json)
                            setBody(json.encodeToString(AnonymousSessionRequest.serializer(), createReq))
                        }
                    createResp.status shouldBe HttpStatusCode.OK
                    val session1 = json.decodeFromString(AuthSessionResponse.serializer(), createResp.bodyAsText())
                    session1.accountState shouldBe "anonymous"
                    session1.expiresAt shouldBe nowMs.get() + 72L * 3_600_000L
                    session1.toString() shouldNotContain session1.accessToken
                    session1.toString() shouldNotContain session1.refreshToken

                    // 2. Idempotent resume with same device_installation_id
                    val resumeResp =
                        client.post("/v1/auth/anonymous") {
                            contentType(ContentType.Application.Json)
                            setBody(json.encodeToString(AnonymousSessionRequest.serializer(), createReq))
                        }
                    resumeResp.status shouldBe HttpStatusCode.OK
                    val session2 = json.decodeFromString(AuthSessionResponse.serializer(), resumeResp.bodyAsText())
                    session2.userId shouldBe session1.userId
                    session2.expiresAt shouldBe session1.expiresAt
                    session2.refreshToken shouldNotBe session1.refreshToken

                    // 3. Access protected route (/v1/rooms) with issued access_token
                    val createRoomResp =
                        client.post(ApiRoutes.ROOMS) {
                            contentType(ContentType.Application.Json)
                            header(HttpHeaders.Authorization, "Bearer ${session2.accessToken}")
                            header("Idempotency-Key", "idem-anon-room-001")
                            setBody(
                                json.encodeToString(
                                    CreateRoomRequest.serializer(),
                                    CreateRoomRequest(
                                        lifecycleMode = RoomLifecycleMode.PERMANENT,
                                        encryptedMetadata = sampleEnvelope(),
                                        ownerEncryptedMemberKey = "enc-owner-key-anon-001",
                                    ),
                                ),
                            )
                        }
                    createRoomResp.status shouldBe HttpStatusCode.Created

                    // 4. Refresh token rotation
                    val refreshResp =
                        client.post("/v1/auth/refresh") {
                            contentType(ContentType.Application.Json)
                            setBody(
                                json.encodeToString(
                                    RefreshTokenRequest.serializer(),
                                    RefreshTokenRequest(refreshToken = session2.refreshToken),
                                ),
                            )
                        }
                    refreshResp.status shouldBe HttpStatusCode.OK
                    val session3 = json.decodeFromString(AuthSessionResponse.serializer(), refreshResp.bodyAsText())
                    session3.userId shouldBe session1.userId
                    session3.expiresAt shouldBe session1.expiresAt
                    session3.refreshToken shouldNotBe session2.refreshToken

                    // Reusing rotated-out refresh token triggers replay detection -> 401 and revokes entire session
                    val reuseResp =
                        client.post("/v1/auth/refresh") {
                            contentType(ContentType.Application.Json)
                            setBody(
                                json.encodeToString(
                                    RefreshTokenRequest.serializer(),
                                    RefreshTokenRequest(refreshToken = session2.refreshToken),
                                ),
                            )
                        }
                    reuseResp.status shouldBe HttpStatusCode.Unauthorized
                    json.decodeFromString(StandardErrorResponse.serializer(), reuseResp.bodyAsText()).code shouldBe "UNAUTHORIZED"

                    // Because replay revoked the entire session, even the newer refresh token (session3) must now fail with 401
                    val postReplayNewTokenResp =
                        client.post("/v1/auth/refresh") {
                            contentType(ContentType.Application.Json)
                            setBody(
                                json.encodeToString(
                                    RefreshTokenRequest.serializer(),
                                    RefreshTokenRequest(refreshToken = session3.refreshToken),
                                ),
                            )
                        }
                    postReplayNewTokenResp.status shouldBe HttpStatusCode.Unauthorized

                    // 5. Logout on already-revoked session returns revoked=false
                    val logoutResp =
                        client.post("/v1/auth/logout") {
                            header(HttpHeaders.Authorization, "Bearer ${session3.accessToken}")
                        }
                    logoutResp.status shouldBe HttpStatusCode.OK
                    val logoutBody = json.decodeFromString(AuthLogoutResponse.serializer(), logoutResp.bodyAsText())
                    logoutBody.revoked shouldBe false

                    // Fresh session logout revokes cleanly (revoked=true) and rejects subsequent refresh
                    val freshCreate =
                        client.post("/v1/auth/anonymous") {
                            contentType(ContentType.Application.Json)
                            setBody(json.encodeToString(AnonymousSessionRequest.serializer(), createReq))
                        }
                    freshCreate.status shouldBe HttpStatusCode.OK
                    val session4 = json.decodeFromString(AuthSessionResponse.serializer(), freshCreate.bodyAsText())
                    val freshLogout =
                        client.post("/v1/auth/logout") {
                            header(HttpHeaders.Authorization, "Bearer ${session4.accessToken}")
                        }
                    freshLogout.status shouldBe HttpStatusCode.OK
                    json.decodeFromString(AuthLogoutResponse.serializer(), freshLogout.bodyAsText()).revoked shouldBe true

                    val afterLogoutRefresh =
                        client.post("/v1/auth/refresh") {
                            contentType(ContentType.Application.Json)
                            setBody(
                                json.encodeToString(
                                    RefreshTokenRequest.serializer(),
                                    RefreshTokenRequest(refreshToken = session4.refreshToken),
                                ),
                            )
                        }
                    afterLogoutRefresh.status shouldBe HttpStatusCode.Unauthorized
                }
            }

            it("rejects refresh with 401 once DB-persisted expires_at has elapsed") {
                val tempDb = Files.createTempFile("anon-auth-expiry-", ".db").toAbsolutePath().toString()
                val nowMs = AtomicLong(1_700_000_000_000L)
                val clockOverride =
                    module {
                        single<ClockProvider> {
                            object : ClockProvider {
                                override fun nowEpochMillis(): Long = nowMs.get()

                                override fun nowIsoUtc(): String = "2026-12-27T00:00:00Z"
                            }
                        }
                    }

                testApplication {
                    application {
                        module(
                            appConfig = buildTestConfig(dbPath = tempDb, anonymousEnabled = true, ttlHours = 1L),
                            overrideModules = listOf(clockOverride),
                            initializeInfrastructure = true,
                        )
                    }

                    val createResp =
                        client.post("/v1/auth/anonymous") {
                            contentType(ContentType.Application.Json)
                            setBody(
                                json.encodeToString(
                                    AnonymousSessionRequest.serializer(),
                                    AnonymousSessionRequest(deviceInstallationId = "device-expiring-001"),
                                ),
                            )
                        }
                    createResp.status shouldBe HttpStatusCode.OK
                    val session = json.decodeFromString(AuthSessionResponse.serializer(), createResp.bodyAsText())

                    // Advance clock past expires_at (1 hour + 1 ms)
                    nowMs.addAndGet(3_600_001L)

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
                }
            }

            it("returns 503 when auth_anonymous_enabled feature flag is disabled") {
                val tempDb = Files.createTempFile("anon-auth-disabled-", ".db").toAbsolutePath().toString()
                testApplication {
                    application {
                        module(
                            appConfig = buildTestConfig(dbPath = tempDb, anonymousEnabled = false),
                            initializeInfrastructure = true,
                        )
                    }

                    val resp =
                        client.post("/v1/auth/anonymous") {
                            contentType(ContentType.Application.Json)
                            setBody(
                                json.encodeToString(
                                    AnonymousSessionRequest.serializer(),
                                    AnonymousSessionRequest(deviceInstallationId = "device-disabled-001"),
                                ),
                            )
                        }
                    resp.status shouldBe HttpStatusCode.ServiceUnavailable
                }
            }
        }
    })
