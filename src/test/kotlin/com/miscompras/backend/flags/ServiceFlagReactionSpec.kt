package com.miscompras.backend.flags

import com.miscompras.backend.contracts.cache.CacheStore
import com.miscompras.backend.contracts.config.AppConfig
import com.miscompras.backend.contracts.config.AppEnvironment
import com.miscompras.backend.contracts.config.CorsConfig
import com.miscompras.backend.contracts.config.DatabaseEngineConfig
import com.miscompras.backend.contracts.config.FeatureFlagKeys
import com.miscompras.backend.contracts.config.FeatureFlagRuntimeConfig
import com.miscompras.backend.contracts.config.FlagProviderKind
import com.miscompras.backend.contracts.config.JwtConfig
import com.miscompras.backend.contracts.config.RateLimitConfig
import com.miscompras.backend.contracts.config.RedisConfig
import com.miscompras.backend.contracts.config.UnleashSdkConfig
import com.miscompras.backend.flags.unleash.UnleashSdkClient
import com.miscompras.backend.infrastructure.common.DefaultClockProvider
import com.miscompras.backend.infrastructure.common.DefaultIdGenerator
import com.miscompras.backend.infrastructure.security.DefaultJwtTokenService
import com.miscompras.backend.module
import com.miscompras.core.contracts.ApiErrorCode
import com.miscompras.core.contracts.ApiHeaders
import com.miscompras.core.contracts.ApiRoutes
import com.miscompras.core.contracts.CreateRoomRequest
import com.miscompras.core.contracts.GetRoomSnapshotResponse
import com.miscompras.core.contracts.RoomResponse
import com.miscompras.core.contracts.StandardErrorCodes
import com.miscompras.core.contracts.StandardErrorResponse
import com.miscompras.core.models.DefaultEncryptionAlgorithms
import com.miscompras.core.models.EncryptedEnvelope
import com.miscompras.core.models.RoomLifecycleMode
import com.miscompras.core.models.createCoreJson
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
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
import org.koin.dsl.module
import java.nio.file.Files
import java.util.UUID

class ServiceFlagReactionSpec :
    DescribeSpec({
        val json = createCoreJson()
        val jwtSecret = "service-flag-reaction-secret-32-bytes!!!"

        fun sampleEnvelope(aad: String? = null) =
            EncryptedEnvelope(
                keyVersion = 1,
                algorithm = DefaultEncryptionAlgorithms.AES_256_GCM,
                nonce = "nonce-1",
                ciphertext = "cipher-1",
                byteLength = 16,
                schemaVersion = 1,
                aad = aad,
            )

        fun issueToken(userId: String): String =
            DefaultJwtTokenService(
                config = JwtConfig(secret = jwtSecret, issuer = "issuer", audience = "audience"),
                clockProvider = DefaultClockProvider(),
                idGenerator = DefaultIdGenerator(),
            ).generateToken(userId = userId)

        fun simConfig(dbPath: String): AppConfig =
            AppConfig(
                environment = AppEnvironment.DEV,
                port = 8080,
                logLevel = "INFO",
                database = DatabaseEngineConfig.Turso(primaryUrl = "jdbc:sqlite:$dbPath"),
                redis = RedisConfig(enabled = false),
                jwt = JwtConfig(secret = jwtSecret, issuer = "issuer", audience = "audience"),
                cors = CorsConfig(listOf("http://localhost:3000")),
                rateLimit =
                    RateLimitConfig(
                        defaultRequestsPerMinute = 100,
                        publicBootstrapRequestsPerMinute = 1,
                        mutationsRequestsPerMinute = 100,
                    ),
                featureFlags =
                    mapOf(
                        FeatureFlagKeys.RATE_LIMIT_ENABLED.propertyKey.lowercase() to false,
                        FeatureFlagKeys.SSE_REALTIME_ENABLED.propertyKey.lowercase() to true,
                        FeatureFlagKeys.E2EE_STRICT_AAD_REQUIRED.propertyKey.lowercase() to false,
                    ),
                featureFlagRuntime =
                    FeatureFlagRuntimeConfig(
                        clientProviders = listOf(FlagProviderKind.UNLEASH, FlagProviderKind.ENV),
                        serverProviders = listOf(FlagProviderKind.UNLEASH, FlagProviderKind.ENV),
                        clientUnleash =
                            UnleashSdkConfig(
                                enabled = true,
                                apiUrl = "http://unleash-client:4242/api/",
                                apiToken = "secret-token-reaction-test",
                            ),
                        serverUnleash =
                            UnleashSdkConfig(
                                enabled = true,
                                apiUrl = "http://unleash-server:4242/api/",
                                apiToken = "secret-token-reaction-test",
                            ),
                    ),
            )

        describe("Hot feature flag reaction on live BFF services without server restart") {
            it("reacts immediately to SSE_REALTIME_ENABLED, RATE_LIMITING_ENABLED, E2EE_STRICT_AAD_REQUIRED, and keeps snapshot healthy") {
                val tempDir = Files.createTempDirectory("miscompras-service-reaction")
                val dbFile = tempDir.resolve("reaction.db").toAbsolutePath().toString()
                val harness = ControllableFlagSimulationHarness()
                val ownerToken = issueToken("owner-hot")

                try {
                    testApplication {
                        application {
                            module(
                                appConfig = simConfig(dbFile),
                                overrideModules =
                                    listOf(
                                        module {
                                            single<UnleashSdkClient> { harness.unleashClient }
                                            single<CacheStore> { harness.cacheStore }
                                        },
                                    ),
                                initializeInfrastructure = true,
                            )
                        }

                        // Initial state: rate limit OFF, SSE ON, strict AAD OFF
                        harness.unleashClient.setBoolean(FeatureFlagKeys.RATE_LIMIT_ENABLED.propertyKey, false)
                        harness.unleashClient.setBoolean(FeatureFlagKeys.SSE_REALTIME_ENABLED.propertyKey, true)
                        harness.unleashClient.setBoolean("sse_realtime_enabled", true)
                        harness.unleashClient.setBoolean(FeatureFlagKeys.E2EE_STRICT_AAD_REQUIRED.propertyKey, false)

                        // 1. Rate limiting OFF -> multiple bootstrap calls exceed quota=1 without 429
                        client.get(ApiRoutes.BOOTSTRAP_CONFIG).status shouldBe HttpStatusCode.OK
                        client.get(ApiRoutes.BOOTSTRAP_CONFIG).status shouldBe HttpStatusCode.OK

                        // Flip RATE_LIMITING_ENABLED ON in hot -> 1st consumes quota, 2nd hits 429
                        harness.unleashClient.setBoolean(FeatureFlagKeys.RATE_LIMIT_ENABLED.propertyKey, true)
                        client.get(ApiRoutes.BOOTSTRAP_CONFIG).status shouldBe HttpStatusCode.OK
                        val limitedRes = client.get(ApiRoutes.BOOTSTRAP_CONFIG)
                        limitedRes.status shouldBe HttpStatusCode.TooManyRequests
                        json.decodeFromString<StandardErrorResponse>(limitedRes.bodyAsText()).code shouldBe
                            StandardErrorCodes.RATE_LIMIT_EXCEEDED

                        // Flip RATE_LIMITING_ENABLED back OFF -> immediately bypasses 429
                        harness.unleashClient.setBoolean(FeatureFlagKeys.RATE_LIMIT_ENABLED.propertyKey, false)
                        client.get(ApiRoutes.BOOTSTRAP_CONFIG).status shouldBe HttpStatusCode.OK

                        // 2. E2EE_STRICT_AAD_REQUIRED OFF -> room creation without AAD succeeds
                        val roomRes =
                            client.post(ApiRoutes.ROOMS) {
                                header(HttpHeaders.Authorization, "Bearer $ownerToken")
                                header(ApiHeaders.IDEMPOTENCY_KEY, UUID.randomUUID().toString())
                                contentType(ContentType.Application.Json)
                                setBody(
                                    json.encodeToString(
                                        CreateRoomRequest(
                                            lifecycleMode = RoomLifecycleMode.PERMANENT,
                                            encryptedMetadata = sampleEnvelope(aad = null),
                                            ownerEncryptedMemberKey = "owner-key",
                                        ),
                                    ),
                                )
                            }
                        roomRes.status shouldBe HttpStatusCode.Created
                        val roomId = json.decodeFromString<RoomResponse>(roomRes.bodyAsText()).room.id

                        // Flip E2EE_STRICT_AAD_REQUIRED ON -> StandardZeroKnowledgeGuard rejects missing AAD immediately
                        harness.unleashClient.setBoolean(FeatureFlagKeys.E2EE_STRICT_AAD_REQUIRED.propertyKey, true)
                        val rejectedRoomRes =
                            client.post(ApiRoutes.ROOMS) {
                                header(HttpHeaders.Authorization, "Bearer $ownerToken")
                                header(ApiHeaders.IDEMPOTENCY_KEY, UUID.randomUUID().toString())
                                contentType(ContentType.Application.Json)
                                setBody(
                                    json.encodeToString(
                                        CreateRoomRequest(
                                            lifecycleMode = RoomLifecycleMode.PERMANENT,
                                            encryptedMetadata = sampleEnvelope(aad = null),
                                            ownerEncryptedMemberKey = "owner-key",
                                        ),
                                    ),
                                )
                            }
                        rejectedRoomRes.status shouldBe HttpStatusCode.BadRequest
                        json.decodeFromString<StandardErrorResponse>(rejectedRoomRes.bodyAsText()).code shouldBe
                            ApiErrorCode.INVALID_ENCRYPTED_ENVELOPE.name

                        // 3. SSE_REALTIME_ENABLED OFF -> returns 503 SERVICE_UNAVAILABLE (NOT FLAG_PROVIDER_UNAVAILABLE)
                        harness.unleashClient.setBoolean(FeatureFlagKeys.SSE_REALTIME_ENABLED.propertyKey, false)
                        val sseOffRes =
                            client.get(ApiRoutes.ROOM_STREAM.replace("{roomId}", roomId)) {
                                header(HttpHeaders.Authorization, "Bearer $ownerToken")
                            }
                        sseOffRes.status shouldBe HttpStatusCode.ServiceUnavailable
                        val sseOffErr = json.decodeFromString<StandardErrorResponse>(sseOffRes.bodyAsText())
                        sseOffErr.code shouldBe StandardErrorCodes.SERVICE_UNAVAILABLE

                        // 4. Snapshot (0.7.3) remains healthy even with unrelated broken flag (FLAG_TYPE_MISMATCH)
                        harness.unleashClient.setTypeMismatch(
                            FeatureFlagKeys.CLOUD_MEDIA_BACKUP_ENABLED.propertyKey,
                            expectedType = "boolean",
                        )
                        val snapRes =
                            client.get(ApiRoutes.ROOM_SNAPSHOT.replace("{roomId}", roomId)) {
                                header(HttpHeaders.Authorization, "Bearer $ownerToken")
                            }
                        snapRes.status shouldBe HttpStatusCode.OK
                        json.decodeFromString<GetRoomSnapshotResponse>(snapRes.bodyAsText()).room.id shouldBe roomId
                    }
                } finally {
                    tempDir.toFile().deleteRecursively()
                }
            }
        }
    })
