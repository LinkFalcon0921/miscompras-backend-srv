package com.miscompras.backend.routes

import com.miscompras.backend.contracts.config.AppConfig
import com.miscompras.backend.contracts.config.AppEnvironment
import com.miscompras.backend.contracts.config.BackendFeatureFlag
import com.miscompras.backend.contracts.config.CacheEngineConfig
import com.miscompras.backend.contracts.config.CorsConfig
import com.miscompras.backend.contracts.config.DatabaseEngineConfig
import com.miscompras.backend.contracts.config.JwtConfig
import com.miscompras.backend.contracts.config.PaginationLimitsConfig
import com.miscompras.backend.contracts.config.RateLimitConfig
import com.miscompras.backend.module
import com.miscompras.core.contracts.ApiRoutes
import com.miscompras.core.contracts.domain.EnvelopePolicyConfig
import com.miscompras.core.models.BootstrapConfigDto
import com.miscompras.core.models.createCoreJson
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.maps.shouldContainKey
import io.kotest.matchers.maps.shouldNotContainKey
import io.kotest.matchers.shouldBe
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import java.nio.file.Files

class BootstrapAndHealthRoutesSpec :
    DescribeSpec({
        val json = createCoreJson()

        describe("Ktor health and /v1/bootstrap/config endpoints on real Turso/SQLite") {
            it("serves 200 OK for /health/live, /health/ready and /v1/bootstrap/config with active flags and quotas") {
                val tempDir = Files.createTempDirectory("miscompras-ktor-bootstrap")
                val dbFile = tempDir.resolve("bootstrap_test.db").toAbsolutePath().toString()
                val config =
                    AppConfig(
                        environment = AppEnvironment.DEV,
                        port = 8080,
                        logLevel = "INFO",
                        database = DatabaseEngineConfig.Turso(primaryUrl = "jdbc:sqlite:$dbFile"),
                        cache = CacheEngineConfig.InMemory(),
                        jwt = JwtConfig("a".repeat(32), "issuer", "audience"),
                        cors = CorsConfig(listOf("http://localhost:3000")),
                        rateLimit = RateLimitConfig(120),
                        envelopePolicy = EnvelopePolicyConfig(maxPayloadBytes = 4096, maxMediaBlobBytes = 2_097_152L),
                        pagination = PaginationLimitsConfig(defaultPageSize = 30, maxPageSize = 150, maxOfflineMutationsBatch = 50),
                        featureFlags =
                            mapOf(
                                BackendFeatureFlag.CACHE_ENABLED.wireKey to false,
                                BackendFeatureFlag.SSE_REALTIME_ENABLED.wireKey to true,
                                BackendFeatureFlag.E2EE_STRICT_AAD_REQUIRED.wireKey to true,
                                BackendFeatureFlag.RATE_LIMITING_ENABLED.wireKey to true,
                            ),
                    )

                try {
                    testApplication {
                        application {
                            module(appConfig = config, initializeInfrastructure = true)
                        }

                        val liveRes = client.get("/health/live")
                        liveRes.status shouldBe HttpStatusCode.OK

                        val readyRes = client.get("/health/ready")
                        readyRes.status shouldBe HttpStatusCode.OK

                        val bootstrapRes = client.get(ApiRoutes.BOOTSTRAP_CONFIG)
                        bootstrapRes.status shouldBe HttpStatusCode.OK

                        val dto = json.decodeFromString<BootstrapConfigDto>(bootstrapRes.bodyAsText())
                        dto.featureFlags.flagsMap shouldContainKey BackendFeatureFlag.E2EE_STRICT_AAD_REQUIRED.wireKey
                        dto.featureFlags.flagsMap[BackendFeatureFlag.E2EE_STRICT_AAD_REQUIRED.wireKey] shouldBe true
                        dto.featureFlags.flagsMap shouldNotContainKey BackendFeatureFlag.RATE_LIMITING_ENABLED.wireKey
                        dto.quotas["e2ee_max_payload_bytes"] shouldBe 4096L
                        dto.quotas["media_max_blob_bytes"] shouldBe 2_097_152L
                        dto.quotas["pagination_max_page_size"] shouldBe 150L
                    }
                } finally {
                    tempDir.toFile().deleteRecursively()
                }
            }
        }
    })
