package com.miscompras.backend.auth

import com.miscompras.backend.config.DefaultEnvConfigLoader
import com.miscompras.backend.contracts.auth.AnonymousSessionRequest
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
import com.miscompras.core.contracts.ApiHeaders
import com.miscompras.core.contracts.ApiRoutes
import com.miscompras.core.contracts.CreateRoomRequest
import com.miscompras.core.contracts.StandardErrorCodes
import com.miscompras.core.contracts.StandardErrorResponse
import com.miscompras.core.models.DefaultEncryptionAlgorithms
import com.miscompras.core.models.EncryptedEnvelope
import com.miscompras.core.models.RoomLifecycleMode
import com.miscompras.core.models.createCoreJson
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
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

class AnonymousHardening083Spec :
    DescribeSpec({
        val json = createCoreJson()
        val jwtSecret = "anonymous-hardening-083-secret-32-bytes!"

        fun buildConfig(
            dbPath: String,
            pepper: String = "pepper-v1",
            previousPepper: String? = null,
            ipRpm: Int = 20,
            deviceRpm: Int = 5,
            rateLimitEnabled: Boolean = true,
            dynamicTtlEnabled: Boolean = false,
        ): AppConfig =
            AppConfig(
                environment = AppEnvironment.LOCAL,
                port = 8080,
                logLevel = "INFO",
                database = DatabaseEngineConfig.Turso(primaryUrl = "jdbc:sqlite:$dbPath", maxPoolSize = 1),
                redis = RedisConfig(enabled = false),
                jwt = JwtConfig(secret = jwtSecret, issuer = "miscompras-test", audience = "miscompras-mobile"),
                cors = CorsConfig(allowedOrigins = listOf("*")),
                rateLimit = RateLimitConfig(authRequestsPerMinute = ipRpm),
                anonymousAuth =
                    AnonymousAuthConfig(
                        ttlHours = 72L,
                        baseTtlHours = 24L,
                        deviceHashPepper = pepper,
                        previousDeviceHashPepper = previousPepper,
                        deviceRequestsPerMinute = deviceRpm,
                    ),
                featureFlags =
                    mapOf(
                        FeatureFlagKeys.RATE_LIMIT_ENABLED.propertyKey.lowercase() to rateLimitEnabled,
                        FeatureFlagKeys.AUTH_ANONYMOUS_ENABLED.propertyKey.lowercase() to true,
                        FeatureFlagKeys.AUTH_ANONYMOUS_DYNAMIC_TTL_ENABLED.propertyKey.lowercase() to dynamicTtlEnabled,
                    ),
            )

        fun sampleEnvelope() =
            EncryptedEnvelope(
                keyVersion = 1,
                algorithm = DefaultEncryptionAlgorithms.AES_256_GCM,
                nonce = "nonce-083",
                ciphertext = "cipher-083",
                byteLength = 32,
                schemaVersion = 1,
            )

        describe("Fail-fast config validation for 0.8.3 env vars") {
            val baseEnv =
                mapOf(
                    "APP_ENV" to "dev",
                    "PORT" to "8080",
                    "DATABASE_URL" to "jdbc:sqlite::memory:",
                    "JWT_SECRET" to jwtSecret,
                    "JWT_ISSUER" to "miscompras-test",
                    "JWT_AUDIENCE" to "miscompras-clients",
                    "CORS_ALLOWED_ORIGINS" to "http://localhost:3000",
                )

            it("rejects previous pepper equal to current pepper without leaking secret values") {
                val secretPepper = "never-leak-this-pepper-secret"
                val env =
                    baseEnv +
                        mapOf(
                            "ANON_DEVICE_HASH_PEPPER" to secretPepper,
                            "ANON_DEVICE_HASH_PREVIOUS_PEPPER" to secretPepper,
                        )
                val ex = shouldThrow<ConfigValidationException> { DefaultEnvConfigLoader { env[it] }.load() }
                ex.message.orEmpty() shouldNotContain secretPepper
            }

            it("rejects ANON_ACCOUNT_BASE_TTL_HOURS > ANON_ACCOUNT_TTL_HOURS and invalid device RPM") {
                val envBadBase =
                    baseEnv +
                        mapOf(
                            "ANON_ACCOUNT_TTL_HOURS" to "12",
                            "ANON_ACCOUNT_BASE_TTL_HOURS" to "24",
                        )
                shouldThrow<ConfigValidationException> { DefaultEnvConfigLoader { envBadBase[it] }.load() }

                val envBadRpm = baseEnv + mapOf("RATE_LIMIT_AUTH_ANONYMOUS_DEVICE_RPM" to "0")
                shouldThrow<ConfigValidationException> { DefaultEnvConfigLoader { envBadRpm[it] }.load() }
            }
        }

        describe("Combined IP + Device rate limiting in AUTH_ANONYMOUS") {
            it("enforces device bucket (Stage 2) independently of IP and emits 429 + Retry-After") {
                val tempDb = Files.createTempFile("anon-rl-dev-", ".db").toAbsolutePath().toString()
                testApplication {
                    application {
                        module(
                            appConfig = buildConfig(dbPath = tempDb, ipRpm = 10, deviceRpm = 2),
                            initializeInfrastructure = true,
                        )
                    }

                    val bodyA = json.encodeToString(AnonymousSessionRequest.serializer(), AnonymousSessionRequest("dev-A"))
                    val bodyB = json.encodeToString(AnonymousSessionRequest.serializer(), AnonymousSessionRequest("dev-B"))

                    client
                        .post("/v1/auth/anonymous") {
                            contentType(ContentType.Application.Json)
                            setBody(bodyA)
                        }.status shouldBe HttpStatusCode.OK
                    client
                        .post("/v1/auth/anonymous") {
                            contentType(ContentType.Application.Json)
                            setBody(bodyA)
                        }.status shouldBe HttpStatusCode.OK

                    val blockedA =
                        client.post("/v1/auth/anonymous") {
                            contentType(ContentType.Application.Json)
                            setBody(bodyA)
                        }
                    blockedA.status shouldBe HttpStatusCode.TooManyRequests
                    blockedA.headers[ApiHeaders.RETRY_AFTER].shouldNotBeNull()
                    json.decodeFromString(StandardErrorResponse.serializer(), blockedA.bodyAsText()).code shouldBe
                        StandardErrorCodes.RATE_LIMIT_EXCEEDED

                    // Different device from same IP still passes because IP quota (10) is not exhausted
                    client
                        .post("/v1/auth/anonymous") {
                            contentType(ContentType.Application.Json)
                            setBody(bodyB)
                        }.status shouldBe HttpStatusCode.OK
                }
            }

            it("enforces IP bucket (Stage 1) across randomized device_installation_id values and respects rate_limiting_enabled=false") {
                val tempDb = Files.createTempFile("anon-rl-ip-", ".db").toAbsolutePath().toString()
                testApplication {
                    application {
                        module(
                            appConfig = buildConfig(dbPath = tempDb, ipRpm = 2, deviceRpm = 10),
                            initializeInfrastructure = true,
                        )
                    }
                    repeat(2) { idx ->
                        client
                            .post("/v1/auth/anonymous") {
                                contentType(ContentType.Application.Json)
                                setBody(
                                    json.encodeToString(
                                        AnonymousSessionRequest.serializer(),
                                        AnonymousSessionRequest("random-dev-$idx"),
                                    ),
                                )
                            }.status shouldBe HttpStatusCode.OK
                    }
                    val blockedIp =
                        client.post("/v1/auth/anonymous") {
                            contentType(ContentType.Application.Json)
                            setBody(
                                json.encodeToString(
                                    AnonymousSessionRequest.serializer(),
                                    AnonymousSessionRequest("random-dev-3"),
                                ),
                            )
                        }
                    blockedIp.status shouldBe HttpStatusCode.TooManyRequests
                }

                // Bypass when FEATURE_RATE_LIMITING_ENABLED=false
                val tempDb2 = Files.createTempFile("anon-rl-bypass-", ".db").toAbsolutePath().toString()
                testApplication {
                    application {
                        module(
                            appConfig = buildConfig(dbPath = tempDb2, ipRpm = 1, deviceRpm = 1, rateLimitEnabled = false),
                            initializeInfrastructure = true,
                        )
                    }
                    repeat(3) {
                        client
                            .post("/v1/auth/anonymous") {
                                contentType(ContentType.Application.Json)
                                setBody(
                                    json.encodeToString(
                                        AnonymousSessionRequest.serializer(),
                                        AnonymousSessionRequest("same-dev-bypass"),
                                    ),
                                )
                            }.status shouldBe HttpStatusCode.OK
                    }
                }
            }
        }

        describe("Pepper rotation with lazy re-hash (CAS)") {
            it("migrates active session from previous_pepper to current_pepper without dropping user_id") {
                val tempDb = Files.createTempFile("anon-pepper-rot-", ".db").toAbsolutePath().toString()
                val deviceId = "device-pepper-migrate-01"
                val reqBody = json.encodeToString(AnonymousSessionRequest.serializer(), AnonymousSessionRequest(deviceId))
                var originalUserId = ""

                // Phase 1: Create session under pepper-v1
                testApplication {
                    application {
                        module(appConfig = buildConfig(dbPath = tempDb, pepper = "pepper-v1"), initializeInfrastructure = true)
                    }
                    val resp =
                        client.post("/v1/auth/anonymous") {
                            contentType(ContentType.Application.Json)
                            setBody(reqBody)
                        }
                    resp.status shouldBe HttpStatusCode.OK
                    originalUserId = json.decodeFromString(AuthSessionResponse.serializer(), resp.bodyAsText()).userId
                }

                // Phase 2: Rotate to pepper-v2 with previous=pepper-v1 -> lazy re-hash preserves user_id
                testApplication {
                    application {
                        module(
                            appConfig = buildConfig(dbPath = tempDb, pepper = "pepper-v2", previousPepper = "pepper-v1"),
                            initializeInfrastructure = true,
                        )
                    }
                    val resp =
                        client.post("/v1/auth/anonymous") {
                            contentType(ContentType.Application.Json)
                            setBody(reqBody)
                        }
                    resp.status shouldBe HttpStatusCode.OK
                    json.decodeFromString(AuthSessionResponse.serializer(), resp.bodyAsText()).userId shouldBe originalUserId
                }

                // Phase 3: Remove previous_pepper -> session is already migrated to pepper-v2
                testApplication {
                    application {
                        module(
                            appConfig = buildConfig(dbPath = tempDb, pepper = "pepper-v2", previousPepper = null),
                            initializeInfrastructure = true,
                        )
                    }
                    val resp =
                        client.post("/v1/auth/anonymous") {
                            contentType(ContentType.Application.Json)
                            setBody(reqBody)
                        }
                    resp.status shouldBe HttpStatusCode.OK
                    json.decodeFromString(AuthSessionResponse.serializer(), resp.bodyAsText()).userId shouldBe originalUserId
                }
            }
        }

        describe("Dynamic TTL upgrade hook (24h -> 72h anchored to created_at)") {
            it("starts at 24h when flag is true, upgrades idempotently to created_at+72h on room creation") {
                val tempDb = Files.createTempFile("anon-dyn-ttl-", ".db").toAbsolutePath().toString()
                val baseNow = 1_700_000_000_000L
                val nowMs = AtomicLong(baseNow)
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
                            appConfig = buildConfig(dbPath = tempDb, dynamicTtlEnabled = true),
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
                                    AnonymousSessionRequest("device-dyn-ttl-01"),
                                ),
                            )
                        }
                    createResp.status shouldBe HttpStatusCode.OK
                    val initial = json.decodeFromString(AuthSessionResponse.serializer(), createResp.bodyAsText())
                    initial.expiresAt shouldBe baseNow + 24L * 3_600_000L

                    // Advance 2 hours before creating room -> upgrade must anchor to baseNow + 72h (NOT now + 72h)
                    nowMs.addAndGet(2L * 3_600_000L)
                    // Refresh first so access_token is valid at baseNow + 2h
                    val refreshedBeforeRoom =
                        client.post("/v1/auth/refresh") {
                            contentType(ContentType.Application.Json)
                            setBody(
                                json.encodeToString(
                                    RefreshTokenRequest.serializer(),
                                    RefreshTokenRequest(initial.refreshToken),
                                ),
                            )
                        }
                    refreshedBeforeRoom.status shouldBe HttpStatusCode.OK
                    val session2 = json.decodeFromString(AuthSessionResponse.serializer(), refreshedBeforeRoom.bodyAsText())
                    session2.expiresAt shouldBe baseNow + 24L * 3_600_000L

                    // Create room -> triggers DefaultAnonymousSessionTtlUpgradeHook
                    val roomResp =
                        client.post(ApiRoutes.ROOMS) {
                            contentType(ContentType.Application.Json)
                            header(HttpHeaders.Authorization, "Bearer ${session2.accessToken}")
                            header(ApiHeaders.IDEMPOTENCY_KEY, "idem-dyn-room-1")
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

                    // Next /v1/auth/refresh reflects upgraded expires_at == baseNow + 72h
                    val refreshedAfterRoom =
                        client.post("/v1/auth/refresh") {
                            contentType(ContentType.Application.Json)
                            setBody(
                                json.encodeToString(
                                    RefreshTokenRequest.serializer(),
                                    RefreshTokenRequest(session2.refreshToken),
                                ),
                            )
                        }
                    refreshedAfterRoom.status shouldBe HttpStatusCode.OK
                    val session3 = json.decodeFromString(AuthSessionResponse.serializer(), refreshedAfterRoom.bodyAsText())
                    session3.expiresAt shouldBe baseNow + 72L * 3_600_000L

                    // Creating a second room is idempotent and never shortens or exceeds baseNow + 72h
                    val roomResp2 =
                        client.post(ApiRoutes.ROOMS) {
                            contentType(ContentType.Application.Json)
                            header(HttpHeaders.Authorization, "Bearer ${session3.accessToken}")
                            header(ApiHeaders.IDEMPOTENCY_KEY, "idem-dyn-room-2")
                            setBody(
                                json.encodeToString(
                                    CreateRoomRequest.serializer(),
                                    CreateRoomRequest(
                                        lifecycleMode = RoomLifecycleMode.PERMANENT,
                                        encryptedMetadata = sampleEnvelope(),
                                        ownerEncryptedMemberKey = "enc-owner-key-2",
                                    ),
                                ),
                            )
                        }
                    roomResp2.status shouldBe HttpStatusCode.Created
                    val refreshedAfterRoom2 =
                        client.post("/v1/auth/refresh") {
                            contentType(ContentType.Application.Json)
                            setBody(
                                json.encodeToString(
                                    RefreshTokenRequest.serializer(),
                                    RefreshTokenRequest(session3.refreshToken),
                                ),
                            )
                        }
                    json.decodeFromString(AuthSessionResponse.serializer(), refreshedAfterRoom2.bodyAsText()).expiresAt shouldBe
                        baseNow + 72L * 3_600_000L
                }
            }
        }
    })
