package com.miscompras.backend.flags

import com.miscompras.backend.contracts.cache.CacheStore
import com.miscompras.backend.contracts.common.ClockProvider
import com.miscompras.backend.contracts.config.AppConfig
import com.miscompras.backend.contracts.config.AppEnvironment
import com.miscompras.backend.contracts.config.BackendFeatureFlag
import com.miscompras.backend.contracts.config.CorsConfig
import com.miscompras.backend.contracts.config.DatabaseEngineConfig
import com.miscompras.backend.contracts.config.FeatureFlagRuntimeConfig
import com.miscompras.backend.contracts.config.FlagProviderMode
import com.miscompras.backend.contracts.config.JwtConfig
import com.miscompras.backend.contracts.config.RateLimitConfig
import com.miscompras.backend.contracts.config.RedisConfig
import com.miscompras.backend.contracts.config.UnleashSdkConfig
import com.miscompras.backend.flags.cache.DefaultCachedFlagProviderLink
import com.miscompras.backend.flags.unleash.UnleashSdkClient
import com.miscompras.backend.module
import com.miscompras.core.contracts.ApiRoutes
import com.miscompras.core.contracts.ErrorCategory
import com.miscompras.core.contracts.StandardErrorResponse
import com.miscompras.core.contracts.flags.FlagAccessError
import com.miscompras.core.contracts.flags.FlagErrorCodes
import com.miscompras.core.models.BootstrapConfigDto
import com.miscompras.core.models.FlagEntry
import com.miscompras.core.models.FlagValue
import com.miscompras.core.models.createCoreJson
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import org.koin.dsl.module
import java.nio.file.Files

class FlagDynamicSimulationSpec :
    DescribeSpec({
        val json = createCoreJson()

        fun simConfig(dbPath: String): AppConfig =
            AppConfig(
                environment = AppEnvironment.STAGING,
                port = 8080,
                logLevel = "INFO",
                database = DatabaseEngineConfig.Turso(primaryUrl = "jdbc:sqlite:$dbPath"),
                redis = RedisConfig(enabled = false),
                jwt = JwtConfig("sim-jwt-secret-key-at-least-32-bytes!!", "issuer", "audience"),
                cors = CorsConfig(listOf("http://localhost:3000")),
                rateLimit = RateLimitConfig(defaultRequestsPerMinute = 200, publicBootstrapRequestsPerMinute = 200),
                featureFlags =
                    mapOf(
                        BackendFeatureFlag.SSE_REALTIME_ENABLED.wireKey to false, // Env fallback B
                        BackendFeatureFlag.E2EE_STRICT_AAD_REQUIRED.wireKey to false,
                        BackendFeatureFlag.RATE_LIMITING_ENABLED.wireKey to false,
                    ),
                featureFlagRuntime =
                    FeatureFlagRuntimeConfig(
                        providerMode = FlagProviderMode.UNLEASH,
                        unleash =
                            UnleashSdkConfig(
                                enabled = true,
                                apiUrl = "http://unleash:4242/api/",
                                apiToken = "unleash-secret-token-never-leak",
                            ),
                        cacheEnabled = true,
                        cacheTtlSeconds = 60L,
                    ),
            )

        describe("Dynamic degradation, recovery, short-circuit, and partial-success simulation") {
            it("completes Unleash -> CacheStore -> EnvBootstrap -> Unleash recovery cycle with deterministic revision") {
                val tempDir = Files.createTempDirectory("miscompras-flag-sim")
                val dbFile = tempDir.resolve("sim.db").toAbsolutePath().toString()
                val harness = ControllableFlagSimulationHarness()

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
                                            single<ClockProvider> { harness.clock }
                                        },
                                    ),
                                initializeInfrastructure = true,
                            )
                        }

                        // Step 1: Healthy Unleash serves Value A (true) and warms CacheStore
                        harness.unleashClient.setBoolean("sse_realtime_enabled", true)
                        harness.unleashClient.setBoolean("e2ee_strict_aad_required", false)
                        val resA1 = client.get(ApiRoutes.BOOTSTRAP_CONFIG)
                        resA1.status shouldBe HttpStatusCode.OK
                        val bodyA1 = resA1.bodyAsText()
                        bodyA1 shouldNotContain "unleash-secret-token-never-leak"
                        val snapA1 = json.decodeFromString<BootstrapConfigDto>(bodyA1).flagSnapshot.shouldNotBeNull()
                        snapA1.source shouldBe "unleash"
                        snapA1.flags["sse_realtime_enabled"] shouldBe FlagEntry.Resolved(FlagValue.BooleanValue(true))

                        // Deterministic revision when nothing changes
                        val snapA2 =
                            json
                                .decodeFromString<BootstrapConfigDto>(client.get(ApiRoutes.BOOTSTRAP_CONFIG).bodyAsText())
                                .flagSnapshot
                                .shouldNotBeNull()
                        snapA2.revision shouldBe snapA1.revision

                        // Step 2: Unleash goes down (Timeout) -> warm L1/L2 cache keeps serving Value A
                        harness.unleashClient.injectFailure(FlagAccessError.Timeout(retryAfterSeconds = 5L))
                        val snapCached =
                            json
                                .decodeFromString<BootstrapConfigDto>(client.get(ApiRoutes.BOOTSTRAP_CONFIG).bodyAsText())
                                .flagSnapshot
                                .shouldNotBeNull()
                        snapCached.source shouldBe DefaultCachedFlagProviderLink.SOURCE_NAME
                        snapCached.flags["sse_realtime_enabled"] shouldBe FlagEntry.Resolved(FlagValue.BooleanValue(true))

                        // Step 3: Cache TTL expires + L2 fails -> EnvBootstrap fallback serves Value B (false) with 200 OK
                        harness.clock.advanceSeconds(61L)
                        harness.cacheStore.expireAll()
                        harness.cacheStore.setFailReads(true)
                        harness.unleashClient.injectFailure(FlagAccessError.ProviderUnavailable(retryAfterSeconds = 5L))
                        val snapFallback =
                            json
                                .decodeFromString<BootstrapConfigDto>(client.get(ApiRoutes.BOOTSTRAP_CONFIG).bodyAsText())
                                .flagSnapshot
                                .shouldNotBeNull()
                        snapFallback.source shouldBe DefaultEnvBootstrapFlagProviderLink.SOURCE_NAME
                        snapFallback.flags["sse_realtime_enabled"] shouldBe FlagEntry.Resolved(FlagValue.BooleanValue(false))
                        snapFallback.revision shouldNotBe snapA1.revision

                        // Step 4: Unleash recovers with Value C (e2ee_strict_aad_required = true) -> updates revision
                        harness.cacheStore.setFailReads(false)
                        harness.unleashClient.clearFailure()
                        harness.unleashClient.setBoolean("sse_realtime_enabled", true)
                        harness.unleashClient.setBoolean("e2ee_strict_aad_required", true)
                        val snapC =
                            json
                                .decodeFromString<BootstrapConfigDto>(client.get(ApiRoutes.BOOTSTRAP_CONFIG).bodyAsText())
                                .flagSnapshot
                                .shouldNotBeNull()
                        snapC.source shouldBe "unleash"
                        snapC.flags["e2ee_strict_aad_required"] shouldBe FlagEntry.Resolved(FlagValue.BooleanValue(true))
                        snapC.revision shouldNotBe snapA1.revision
                        snapC.revision shouldNotBe snapFallback.revision
                    }
                } finally {
                    tempDir.toFile().deleteRecursively()
                }
            }

            it("short-circuits Unauthorized (401) and Ineligible (403) even when CacheStore is warm") {
                val tempDir = Files.createTempDirectory("miscompras-flag-shortcircuit")
                val dbFile = tempDir.resolve("sc.db").toAbsolutePath().toString()
                val harness = ControllableFlagSimulationHarness()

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
                                            single<ClockProvider> { harness.clock }
                                        },
                                    ),
                                initializeInfrastructure = true,
                            )
                        }

                        // Warm cache first
                        harness.unleashClient.setBoolean("sse_realtime_enabled", true)
                        client.get(ApiRoutes.BOOTSTRAP_CONFIG).status shouldBe HttpStatusCode.OK

                        // Unauthorized must short-circuit to 401 without leaking token or using cache
                        harness.unleashClient.injectFailure(FlagAccessError.Unauthorized())
                        val unauthRes = client.get(ApiRoutes.BOOTSTRAP_CONFIG)
                        unauthRes.status shouldBe HttpStatusCode.Unauthorized
                        val unauthBody = unauthRes.bodyAsText()
                        unauthBody shouldNotContain "unleash-secret-token-never-leak"
                        val unauthErr = json.decodeFromString<StandardErrorResponse>(unauthBody)
                        unauthErr.code shouldBe FlagErrorCodes.FLAG_UNAUTHORIZED
                        unauthErr.category shouldBe ErrorCategory.AUTH

                        // Ineligible must short-circuit to 403 without using cache
                        harness.unleashClient.injectFailure(FlagAccessError.Ineligible())
                        val ineligibleRes = client.get(ApiRoutes.BOOTSTRAP_CONFIG)
                        ineligibleRes.status shouldBe HttpStatusCode.Forbidden
                        val ineligibleErr = json.decodeFromString<StandardErrorResponse>(ineligibleRes.bodyAsText())
                        ineligibleErr.code shouldBe FlagErrorCodes.FLAG_INELIGIBLE
                        ineligibleErr.category shouldBe ErrorCategory.AUTH
                    }
                } finally {
                    tempDir.toFile().deleteRecursively()
                }
            }

            it("serves partial success when one flag has FLAG_TYPE_MISMATCH alongside healthy flags") {
                val tempDir = Files.createTempDirectory("miscompras-flag-partial")
                val dbFile = tempDir.resolve("partial.db").toAbsolutePath().toString()
                val harness = ControllableFlagSimulationHarness()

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
                                            single<ClockProvider> { harness.clock }
                                        },
                                    ),
                                initializeInfrastructure = true,
                            )
                        }

                        harness.unleashClient.setBoolean("sse_realtime_enabled", true)
                        harness.unleashClient.setTypeMismatch("e2ee_strict_aad_required", expectedType = "boolean")

                        val res = client.get(ApiRoutes.BOOTSTRAP_CONFIG)
                        res.status shouldBe HttpStatusCode.OK
                        val snap =
                            json
                                .decodeFromString<BootstrapConfigDto>(res.bodyAsText())
                                .flagSnapshot
                                .shouldNotBeNull()
                        snap.flags["sse_realtime_enabled"] shouldBe FlagEntry.Resolved(FlagValue.BooleanValue(true))
                        val failed =
                            snap.flags["e2ee_strict_aad_required"].shouldBeInstanceOf<FlagEntry.Failed>()
                        failed.error.code shouldBe FlagErrorCodes.FLAG_TYPE_MISMATCH
                        failed.error.details["expected_type"] shouldBe "boolean"
                        failed.error.details.toString() shouldNotContain "unleash-secret-token-never-leak"
                    }
                } finally {
                    tempDir.toFile().deleteRecursively()
                }
            }
        }
    })
