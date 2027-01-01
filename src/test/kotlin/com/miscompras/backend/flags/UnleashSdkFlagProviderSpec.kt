package com.miscompras.backend.flags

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
import com.miscompras.backend.flags.unleash.DefaultUnleashSdkClient
import com.miscompras.backend.flags.unleash.UnleashSdkClient
import com.miscompras.backend.module
import com.miscompras.core.contracts.ApiRoutes
import com.miscompras.core.contracts.flags.FlagAccessError
import com.miscompras.core.contracts.flags.FlagAccessException
import com.miscompras.core.contracts.flags.FlagErrorCodes
import com.miscompras.core.contracts.flags.FlagProviderLink
import com.miscompras.core.contracts.flags.FlagValueParser
import com.miscompras.core.models.BootstrapConfigDto
import com.miscompras.core.models.FlagEntry
import com.miscompras.core.models.FlagEnvironment
import com.miscompras.core.models.FlagEvaluationContext
import com.miscompras.core.models.FlagPlatform
import com.miscompras.core.models.FlagValue
import com.miscompras.core.models.createCoreJson
import io.getunleash.MoreOperations
import io.getunleash.Unleash
import io.getunleash.UnleashContext
import io.getunleash.variant.Payload
import io.getunleash.variant.Variant
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.maps.shouldContainKey
import io.kotest.matchers.maps.shouldNotContainKey
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import java.nio.file.Files

class UnleashSdkFlagProviderSpec :
    DescribeSpec({
        val json = createCoreJson()

        fun testConfig(
            dbPath: String,
            unleashEnabled: Boolean,
            cacheEnabled: Boolean = true,
        ): AppConfig =
            AppConfig(
                environment = AppEnvironment.STAGING,
                port = 8080,
                logLevel = "INFO",
                database = DatabaseEngineConfig.Turso(primaryUrl = "jdbc:sqlite:$dbPath"),
                redis = RedisConfig(enabled = false),
                jwt = JwtConfig("a".repeat(32), "issuer", "audience"),
                cors = CorsConfig(listOf("http://localhost:3000")),
                rateLimit = RateLimitConfig(defaultRequestsPerMinute = 120),
                featureFlags =
                    mapOf(
                        FeatureFlagKeys.RATE_LIMIT_ENABLED.propertyKey.lowercase() to false,
                        FeatureFlagKeys.CACHE_ENABLED.propertyKey.lowercase() to false,
                        FeatureFlagKeys.SSE_REALTIME_ENABLED.propertyKey.lowercase() to true,
                    ),
                featureFlagRuntime =
                    FeatureFlagRuntimeConfig(
                        clientProviders =
                            if (unleashEnabled) {
                                listOf(FlagProviderKind.UNLEASH, FlagProviderKind.ENV)
                            } else {
                                listOf(FlagProviderKind.ENV)
                            },
                        serverProviders =
                            if (unleashEnabled) {
                                listOf(FlagProviderKind.UNLEASH, FlagProviderKind.ENV)
                            } else {
                                listOf(FlagProviderKind.ENV)
                            },
                        clientUnleash =
                            UnleashSdkConfig(
                                enabled = unleashEnabled,
                                apiUrl = if (unleashEnabled) "http://unleash-client:4242/api/" else null,
                                apiToken = if (unleashEnabled) "secret-unleash-api-token-xyz" else null,
                            ),
                        serverUnleash =
                            UnleashSdkConfig(
                                enabled = unleashEnabled,
                                apiUrl = if (unleashEnabled) "http://unleash-server:4242/api/" else null,
                                apiToken = if (unleashEnabled) "secret-unleash-api-token-xyz" else null,
                            ),
                    ),
            )

        describe("DefaultUnleashSdkClient wrapper") {
            it("resolves Boolean, String, Long, Json, and per-flag FLAG_TYPE_MISMATCH while sanitizing UnleashContext") {
                val app =
                    koinApplication {
                        modules(
                            com.miscompras.backend.di
                                .allAppModules(testConfig(":memory:", false)),
                        )
                    }
                try {
                    val parser = app.koin.get<FlagValueParser>()
                    val mockUnleash = mockk<Unleash>(relaxed = true)
                    val mockMore = mockk<MoreOperations>()
                    every { mockUnleash.more() } returns mockMore
                    every { mockMore.featureToggleNames } returns
                        listOf(
                            "sse_realtime_enabled",
                            "text_banner",
                            "max_items",
                            "json_cfg",
                            "broken_long",
                            "database_url",
                        )

                    val capturedContext = slot<UnleashContext>()
                    every { mockUnleash.isEnabled(any<String>(), capture(capturedContext), any<Boolean>()) } returns true
                    every { mockUnleash.getVariant(eq("sse_realtime_enabled"), any<UnleashContext>()) } returns Variant.DISABLED_VARIANT
                    every { mockUnleash.getVariant(eq("text_banner"), any<UnleashContext>()) } returns
                        Variant("v-str", Payload("string", "Hola"), true, true)
                    every { mockUnleash.getVariant(eq("max_items"), any<UnleashContext>()) } returns
                        Variant("v-num", Payload("number", "42"), true, true)
                    every { mockUnleash.getVariant(eq("json_cfg"), any<UnleashContext>()) } returns
                        Variant("v-json", Payload("json", """{"retries":3}"""), true, true)
                    every { mockUnleash.getVariant(eq("broken_long"), any<UnleashContext>()) } returns
                        Variant("v-bad", Payload("long", "not-a-long"), true, true)

                    val sdkClient =
                        DefaultUnleashSdkClient(
                            config =
                                UnleashSdkConfig(
                                    enabled = true,
                                    apiUrl = "http://unleash:4242/api/",
                                    apiToken = "secret-unleash-api-token-xyz",
                                ),
                            flagValueParser = parser,
                            flagSafetyPolicy = DefaultFlagSafetyPolicy(),
                            unleashInstance = mockUnleash,
                        )

                    val backendCtx =
                        FlagEvaluationContext(
                            userId = "user-123",
                            platform = FlagPlatform.BACKEND,
                            environment = FlagEnvironment.STAGING,
                            attributes =
                                mapOf(
                                    "cohort" to "beta",
                                    "database_url" to "jdbc:postgresql://secret/db",
                                    "unleash_api_token" to "secret-unleash-api-token-xyz",
                                ),
                        )

                    sdkClient.isInitialized() shouldBe true
                    sdkClient.evaluateToggle("sse_realtime_enabled", backendCtx, "staging") shouldBe
                        FlagEntry.Resolved(FlagValue.BooleanValue(true))
                    sdkClient.evaluateToggle("text_banner", backendCtx, "staging") shouldBe
                        FlagEntry.Resolved(FlagValue.StringValue("Hola"))
                    sdkClient.evaluateToggle("max_items", backendCtx, "staging") shouldBe
                        FlagEntry.Resolved(FlagValue.LongValue(42L))
                    sdkClient.evaluateToggle("json_cfg", backendCtx, "staging") shouldBe
                        FlagEntry.Resolved(FlagValue.JsonValue(JsonObject(mapOf("retries" to JsonPrimitive(3)))))

                    val failed =
                        sdkClient
                            .evaluateToggle("broken_long", backendCtx, "staging")
                            .shouldBeInstanceOf<FlagEntry.Failed>()
                    failed.error.code shouldBe FlagErrorCodes.FLAG_TYPE_MISMATCH
                    failed.error.details["expected_type"] shouldBe "long"

                    // Secret keys must never be copied into UnleashContext
                    val props = capturedContext.captured.properties
                    props["platform"] shouldBe "BACKEND"
                    props["cohort"] shouldBe "beta"
                    props shouldNotContainKey "database_url"
                    props shouldNotContainKey "unleash_api_token"
                    capturedContext.captured.userId.get() shouldBe "user-123"
                    capturedContext.captured.environment.get() shouldBe "staging"

                    // Prohibited flag key returns null
                    sdkClient.evaluateToggle("database_url", backendCtx, "staging") shouldBe null

                    // Idempotent shutdown
                    sdkClient.shutdown()
                    sdkClient.shutdown()
                    verify(exactly = 1) { mockUnleash.shutdown() }
                } finally {
                    app.close()
                }
            }
        }

        describe("Koin & Ktor bootstrap lifecycle with UNLEASH_ENABLED=false and UNLEASH_ENABLED=true") {
            it("starts cleanly with UNLEASH_ENABLED=false and serves env-bootstrap snapshot") {
                val tempDir = Files.createTempDirectory("miscompras-unleash-off")
                val dbFile = tempDir.resolve("off.db").toAbsolutePath().toString()
                try {
                    testApplication {
                        application {
                            module(appConfig = testConfig(dbFile, unleashEnabled = false), initializeInfrastructure = true)
                        }
                        val res = client.get(ApiRoutes.BOOTSTRAP_CONFIG)
                        res.status shouldBe HttpStatusCode.OK
                        val dto = json.decodeFromString<BootstrapConfigDto>(res.bodyAsText())
                        dto.flagSnapshot.shouldNotBeNull().source shouldBe DefaultEnvBootstrapFlagProviderLink.SOURCE_NAME
                    }
                } finally {
                    tempDir.toFile().deleteRecursively()
                }
            }

            it("falls back to env-bootstrap on Unleash timeout without breaking 200 OK bootstrap and shuts down cleanly") {
                val tempDir = Files.createTempDirectory("miscompras-unleash-on")
                val dbFile = tempDir.resolve("on.db").toAbsolutePath().toString()
                val stubClient = mockk<UnleashSdkClient>(relaxed = true)
                every { stubClient.listToggleNames() } throws
                    FlagAccessException(FlagAccessError.Timeout(retryAfterSeconds = 5L))

                try {
                    testApplication {
                        application {
                            module(
                                appConfig = testConfig(dbFile, unleashEnabled = true, cacheEnabled = false),
                                overrideModules = listOf(module { single<UnleashSdkClient> { stubClient } }),
                                initializeInfrastructure = true,
                            )
                        }
                        val res = client.get(ApiRoutes.BOOTSTRAP_CONFIG)
                        res.status shouldBe HttpStatusCode.OK
                        val body = res.bodyAsText()
                        body shouldNotContain "secret-unleash-api-token-xyz"
                        val dto = json.decodeFromString<BootstrapConfigDto>(body)
                        val snap = dto.flagSnapshot.shouldNotBeNull()
                        snap.source shouldBe DefaultEnvBootstrapFlagProviderLink.SOURCE_NAME
                        snap.flags shouldContainKey "SSE_REALTIME_ENABLED"
                        snap.flags shouldNotContainKey "rate_limiting_enabled"
                    }
                    verify(atLeast = 1) { stubClient.shutdown() }
                } finally {
                    tempDir.toFile().deleteRecursively()
                }
            }

            it("short-circuits immediately on Ineligible without falling back to EnvBootstrapFlagProviderLink") {
                val stubClient = mockk<UnleashSdkClient>(relaxed = true)
                every { stubClient.listToggleNames() } throws FlagAccessException(FlagAccessError.Ineligible())

                val app =
                    koinApplication {
                        modules(
                            com.miscompras.backend.di.allAppModules(
                                testConfig(":memory:", unleashEnabled = true, cacheEnabled = false),
                            ) + module { single<UnleashSdkClient> { stubClient } },
                        )
                    }
                try {
                    val chain = app.koin.get<FlagProviderLink>()
                    shouldThrow<FlagAccessException> {
                        chain.evaluateSnapshot(
                            FlagEvaluationContext(platform = FlagPlatform.MOBILE, environment = FlagEnvironment.STAGING),
                        )
                    }.error.shouldBeInstanceOf<FlagAccessError.Ineligible>()
                } finally {
                    app.close()
                }
            }
        }
    })
