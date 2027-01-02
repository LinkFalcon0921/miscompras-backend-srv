package com.miscompras.backend.routes

import com.miscompras.backend.contracts.cache.CacheStore
import com.miscompras.backend.contracts.config.AppConfig
import com.miscompras.backend.contracts.config.AppEnvironment
import com.miscompras.backend.contracts.config.CorsConfig
import com.miscompras.backend.contracts.config.DatabaseEngineConfig
import com.miscompras.backend.contracts.config.FeatureFlagKeys
import com.miscompras.backend.contracts.config.JwtConfig
import com.miscompras.backend.contracts.config.PaginationLimitsConfig
import com.miscompras.backend.contracts.config.RateLimitConfig
import com.miscompras.backend.contracts.config.RedisConfig
import com.miscompras.backend.contracts.health.ComponentHealth
import com.miscompras.backend.contracts.health.HealthStatus
import com.miscompras.backend.module
import com.miscompras.core.contracts.ApiHeaders
import com.miscompras.core.contracts.ApiRoutes
import com.miscompras.core.contracts.StandardErrorCodes
import com.miscompras.core.contracts.StandardErrorResponse
import com.miscompras.core.contracts.domain.EnvelopePolicyConfig
import com.miscompras.core.models.BootstrapConfigDto
import com.miscompras.core.models.createCoreJson
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.maps.shouldNotContainKey
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import org.koin.dsl.module
import java.nio.file.Files
import kotlin.time.Duration

class BootstrapAndHealthRoutesSpec :
    DescribeSpec({
        val json = createCoreJson()

        describe("Ktor health and /v1/bootstrap/config endpoints on real Turso/SQLite") {
            it("serves 200 OK with security headers and enforces PUBLIC_BOOTSTRAP rate limit without throttling health") {
                val tempDir = Files.createTempDirectory("miscompras-ktor-bootstrap")
                val dbFile = tempDir.resolve("bootstrap_test.db").toAbsolutePath().toString()
                val config =
                    AppConfig(
                        environment = AppEnvironment.DEV,
                        port = 8080,
                        logLevel = "INFO",
                        database = DatabaseEngineConfig.Turso(primaryUrl = "jdbc:sqlite:$dbFile"),
                        redis = RedisConfig(enabled = false),
                        jwt = JwtConfig("a".repeat(32), "issuer", "audience"),
                        cors = CorsConfig(listOf("http://localhost:3000")),
                        rateLimit =
                            RateLimitConfig(
                                defaultRequestsPerMinute = 120,
                                publicBootstrapRequestsPerMinute = 2,
                            ),
                        envelopePolicy = EnvelopePolicyConfig(maxPayloadBytes = 4096, maxMediaBlobBytes = 2_097_152L),
                        pagination = PaginationLimitsConfig(defaultPageSize = 30, maxPageSize = 150, maxOfflineMutationsBatch = 50),
                        featureFlags =
                            mapOf(
                                FeatureFlagKeys.CACHE_ENABLED.propertyKey.lowercase() to false,
                                FeatureFlagKeys.SSE_REALTIME_ENABLED.propertyKey.lowercase() to true,
                                FeatureFlagKeys.E2EE_STRICT_AAD_REQUIRED.propertyKey.lowercase() to true,
                                FeatureFlagKeys.RATE_LIMIT_ENABLED.propertyKey.lowercase() to true,
                            ),
                    )

                try {
                    testApplication {
                        application {
                            module(appConfig = config, initializeInfrastructure = true)
                        }

                        val liveRes = client.get("/health/live")
                        liveRes.status shouldBe HttpStatusCode.OK
                        liveRes.headers["X-Content-Type-Options"] shouldBe "nosniff"
                        liveRes.headers["X-Frame-Options"] shouldBe "DENY"
                        liveRes.headers["Referrer-Policy"] shouldBe "no-referrer"

                        val readyRes = client.get("/health/ready")
                        readyRes.status shouldBe HttpStatusCode.OK
                        val readiness = json.decodeFromString<ReadinessResponse>(readyRes.bodyAsText())
                        readiness.status shouldBe "UP"
                        readiness.dependencies.database shouldBe "UP"
                        readiness.dependencies.cache shouldBe "disabled"
                        readiness.components.shouldNotBeEmpty()
                        val dbComponent =
                            readiness.components.firstOrNull { !it.name.contains("cache", ignoreCase = true) }
                        dbComponent.shouldNotBeNull()
                        dbComponent.status shouldBe "UP"
                        dbComponent.latencyMs.shouldNotBeNull()
                        dbComponent.reason.shouldBeNull()
                        val cacheComponent = readiness.components.firstOrNull { it.name == "in-memory-cache" }
                        cacheComponent.shouldNotBeNull()
                        cacheComponent.status shouldBe "UP"
                        cacheComponent.latencyMs.shouldNotBeNull()
                        cacheComponent.reason.shouldBeNull()

                        val bootstrapRes = client.get(ApiRoutes.BOOTSTRAP_CONFIG)
                        bootstrapRes.status shouldBe HttpStatusCode.OK
                        bootstrapRes.headers["X-Content-Type-Options"] shouldBe "nosniff"
                        bootstrapRes.headers[HttpHeaders.CacheControl] shouldBe "no-store"

                        val dto = json.decodeFromString<BootstrapConfigDto>(bootstrapRes.bodyAsText())
                        val snapshot = dto.flagSnapshot.shouldNotBeNull()
                        val strictAadEntry =
                            snapshot.flags[FeatureFlagKeys.E2EE_STRICT_AAD_REQUIRED.name]
                                ?: snapshot.flags[FeatureFlagKeys.E2EE_STRICT_AAD_REQUIRED.name.lowercase()]
                        (strictAadEntry as? com.miscompras.core.models.FlagEntry.Resolved)?.data shouldBe
                            com.miscompras.core.models.FlagValue
                                .BooleanValue(true)
                        snapshot.flags shouldNotContainKey FeatureFlagKeys.RATE_LIMIT_ENABLED.propertyKey.lowercase()
                        dto.featureFlags.allowedInviteDurations shouldBe
                            com.miscompras.core.models.InviteDurationPreset.DEFAULT_PRESETS
                        dto.quotas["e2ee_max_payload_bytes"] shouldBe 4096L
                        dto.quotas["media_max_blob_bytes"] shouldBe 2_097_152L
                        dto.quotas["pagination_max_page_size"] shouldBe 150L

                        // Second call succeeds; third call hits PUBLIC_BOOTSTRAP rate limit
                        client.get(ApiRoutes.BOOTSTRAP_CONFIG).status shouldBe HttpStatusCode.OK
                        val limitedRes = client.get(ApiRoutes.BOOTSTRAP_CONFIG)
                        limitedRes.status shouldBe HttpStatusCode.TooManyRequests
                        limitedRes.headers[ApiHeaders.RETRY_AFTER].shouldNotBeNull()
                        json.decodeFromString<StandardErrorResponse>(limitedRes.bodyAsText()).code shouldBe
                            StandardErrorCodes.RATE_LIMIT_EXCEEDED

                        // Health probes remain unaffected
                        client.get("/health/live").status shouldBe HttpStatusCode.OK
                        client.get("/health/ready").status shouldBe HttpStatusCode.OK
                    }
                } finally {
                    tempDir.toFile().deleteRecursively()
                }
            }

            it("returns 503 on /health/ready when Valkey probe fails while keeping /health/live 200") {
                val tempDir = Files.createTempDirectory("miscompras-ktor-unhealthy-valkey")
                val dbFile = tempDir.resolve("health_test.db").toAbsolutePath().toString()
                val config =
                    AppConfig(
                        environment = AppEnvironment.DEV,
                        port = 8080,
                        logLevel = "INFO",
                        database = DatabaseEngineConfig.Turso(primaryUrl = "jdbc:sqlite:$dbFile"),
                        redis = RedisConfig(enabled = true, uri = "redis://localhost:6379"),
                        jwt = JwtConfig("a".repeat(32), "issuer", "audience"),
                        cors = CorsConfig(listOf("http://localhost:3000")),
                        rateLimit = RateLimitConfig(),
                    )
                val unhealthyCacheOverride =
                    module {
                        single<CacheStore> {
                            object : CacheStore {
                                override val componentName: String = "valkey-cache"

                                override suspend fun get(key: String): String? = null

                                override suspend fun set(
                                    key: String,
                                    value: String,
                                    ttl: Duration,
                                ) = Unit

                                override suspend fun delete(key: String): Boolean = false

                                override suspend fun ping(): Boolean = false

                                override suspend fun checkHealth(): ComponentHealth =
                                    ComponentHealth(
                                        component = componentName,
                                        status = HealthStatus.Unhealthy("Valkey unreachable"),
                                        latencyMs = 5L,
                                    )

                                override fun close() = Unit
                            }
                        }
                    }

                try {
                    testApplication {
                        application {
                            module(
                                appConfig = config,
                                overrideModules = listOf(unhealthyCacheOverride),
                                initializeInfrastructure = true,
                            )
                        }
                        client.get("/health/live").status shouldBe HttpStatusCode.OK
                        val readyRes = client.get("/health/ready")
                        readyRes.status shouldBe HttpStatusCode.ServiceUnavailable
                        val readiness = json.decodeFromString<ReadinessResponse>(readyRes.bodyAsText())
                        readiness.status shouldBe "DOWN"
                        readiness.dependencies.database shouldBe "UP"
                        readiness.dependencies.cache shouldBe "DOWN"
                        val cacheComponent = readiness.components.firstOrNull { it.name == "valkey-cache" }
                        cacheComponent.shouldNotBeNull()
                        cacheComponent.status shouldBe "DOWN"
                        cacheComponent.latencyMs shouldBe 5L
                        cacheComponent.reason shouldBe "Valkey unreachable"
                    }
                } finally {
                    tempDir.toFile().deleteRecursively()
                }
            }

            it("redacts sensitive URIs or credentials and preserves safe degraded reasons on /health/ready") {
                val tempDir = Files.createTempDirectory("miscompras-ktor-sanitized-health")
                val dbFile = tempDir.resolve("sanitized_health.db").toAbsolutePath().toString()
                val config =
                    AppConfig(
                        environment = AppEnvironment.DEV,
                        port = 8080,
                        logLevel = "INFO",
                        database = DatabaseEngineConfig.Turso(primaryUrl = "jdbc:sqlite:$dbFile"),
                        redis = RedisConfig(enabled = true, uri = "redis://localhost:6379"),
                        jwt = JwtConfig("a".repeat(32), "issuer", "audience"),
                        cors = CorsConfig(listOf("http://localhost:3000")),
                        rateLimit = RateLimitConfig(),
                    )
                val sensitiveReasonOverride =
                    module {
                        single<CacheStore> {
                            object : CacheStore {
                                override val componentName: String = "valkey-cache"

                                override suspend fun get(key: String): String? = null

                                override suspend fun set(
                                    key: String,
                                    value: String,
                                    ttl: Duration,
                                ) = Unit

                                override suspend fun delete(key: String): Boolean = false

                                override suspend fun ping(): Boolean = false

                                override suspend fun checkHealth(): ComponentHealth =
                                    ComponentHealth(
                                        component = componentName,
                                        status = HealthStatus.Degraded("redis://user:supersecret@valkey:6379 timeout"),
                                        latencyMs = 12L,
                                    )

                                override fun close() = Unit
                            }
                        }
                    }

                try {
                    testApplication {
                        application {
                            module(
                                appConfig = config,
                                overrideModules = listOf(sensitiveReasonOverride),
                                initializeInfrastructure = true,
                            )
                        }
                        val readyRes = client.get("/health/ready")
                        readyRes.status shouldBe HttpStatusCode.ServiceUnavailable
                        val rawBody = readyRes.bodyAsText()
                        rawBody shouldNotContain "supersecret"
                        rawBody shouldNotContain "redis://"
                        val readiness = json.decodeFromString<ReadinessResponse>(rawBody)
                        val cacheComponent = readiness.components.firstOrNull { it.name == "valkey-cache" }
                        cacheComponent.shouldNotBeNull()
                        cacheComponent.status shouldBe "DEGRADED"
                        cacheComponent.latencyMs shouldBe 12L
                        cacheComponent.reason shouldBe "Component reported degraded."
                    }
                } finally {
                    tempDir.toFile().deleteRecursively()
                }
            }
        }
    })
