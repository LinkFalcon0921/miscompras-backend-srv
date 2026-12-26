package com.miscompras.backend.flags

import com.miscompras.backend.config.DefaultFeatureFlagProvider
import com.miscompras.backend.config.DefaultHierarchicalConfigSource
import com.miscompras.backend.contracts.config.AppConfig
import com.miscompras.backend.contracts.config.AppEnvironment
import com.miscompras.backend.contracts.config.BackendFeatureFlag
import com.miscompras.backend.contracts.config.ConfigSource
import com.miscompras.backend.contracts.config.CorsConfig
import com.miscompras.backend.contracts.config.DatabaseEngineConfig
import com.miscompras.backend.contracts.config.JwtConfig
import com.miscompras.backend.contracts.config.RateLimitConfig
import com.miscompras.backend.contracts.config.RedisConfig
import com.miscompras.backend.errors.DefaultErrorHandlerChainFactory
import com.miscompras.backend.errors.ErrorHandlingContext
import com.miscompras.backend.errors.ErrorHandlingOutcome
import com.miscompras.backend.module
import com.miscompras.backend.plugins.configureSerialization
import com.miscompras.backend.plugins.configureStatusPages
import com.miscompras.core.contracts.ApiHeaders
import com.miscompras.core.contracts.ApiRoutes
import com.miscompras.core.contracts.ErrorCategory
import com.miscompras.core.contracts.StandardErrorResponse
import com.miscompras.core.contracts.flags.FeatureFlagEvaluator
import com.miscompras.core.contracts.flags.FlagAccessError
import com.miscompras.core.contracts.flags.FlagAccessException
import com.miscompras.core.contracts.flags.FlagErrorCodes
import com.miscompras.core.contracts.flags.ScopedFlagManager
import com.miscompras.core.models.BootstrapConfigDto
import com.miscompras.core.models.FlagEntry
import com.miscompras.core.models.FlagEnvironment
import com.miscompras.core.models.FlagEvaluationContext
import com.miscompras.core.models.FlagPlatform
import com.miscompras.core.models.FlagValueType
import com.miscompras.core.models.createCoreJson
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.maps.shouldContainKey
import io.kotest.matchers.maps.shouldNotContainKey
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.koin.core.qualifier.named
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import java.nio.file.Files

class EnvBootstrapFlagsSpec :
    DescribeSpec({
        val json = createCoreJson()

        fun baseConfig(
            environment: AppEnvironment = AppEnvironment.DEV,
            dbPath: String = ":memory:",
            featureFlags: Map<String, Boolean> =
                mapOf(
                    BackendFeatureFlag.CACHE_ENABLED.wireKey to false,
                    BackendFeatureFlag.SSE_REALTIME_ENABLED.wireKey to true,
                    BackendFeatureFlag.RATE_LIMITING_ENABLED.wireKey to false,
                    BackendFeatureFlag.E2EE_STRICT_AAD_REQUIRED.wireKey to true,
                ),
            backendBootstrapSecret: String? = null,
        ): AppConfig =
            AppConfig(
                environment = environment,
                port = 8080,
                logLevel = "INFO",
                database = DatabaseEngineConfig.Turso(primaryUrl = "jdbc:sqlite:$dbPath"),
                redis = RedisConfig(enabled = false),
                jwt = JwtConfig("a".repeat(32), "issuer", "audience"),
                cors = CorsConfig(listOf("http://localhost:3000")),
                rateLimit = RateLimitConfig(defaultRequestsPerMinute = 120),
                featureFlags = featureFlags,
                backendBootstrapSecret = backendBootstrapSecret,
            )

        describe("DefaultEnvEnvironmentKeyMapper") {
            it("maps default aliases and falls back to DEV for unknown or QA environments") {
                val mapper = DefaultEnvEnvironmentKeyMapper()

                mapper.toFlagEnvironment("dev") shouldBe FlagEnvironment.DEV
                mapper.toFlagEnvironment("development") shouldBe FlagEnvironment.DEV
                mapper.toFlagEnvironment("local") shouldBe FlagEnvironment.DEV
                mapper.toFlagEnvironment("qa") shouldBe FlagEnvironment.DEV
                mapper.toFlagEnvironment("staging") shouldBe FlagEnvironment.STAGING
                mapper.toFlagEnvironment("prod") shouldBe FlagEnvironment.PROD
                mapper.toFlagEnvironment("production") shouldBe FlagEnvironment.PROD
                mapper.toFlagEnvironment("sandbox-ephemeral") shouldBe FlagEnvironment.DEV
                mapper.toFlagEnvironment(null) shouldBe FlagEnvironment.DEV

                mapper.toFlagEnvironment(AppEnvironment.QA) shouldBe FlagEnvironment.DEV
                mapper.toFlagEnvironment(AppEnvironment.STAGING) shouldBe FlagEnvironment.STAGING
                mapper.toFlagEnvironment(AppEnvironment.PRODUCTION) shouldBe FlagEnvironment.PROD
            }

            it("supports configurable custom aliases and environment keys from ConfigSource") {
                val source =
                    DefaultHierarchicalConfigSource(
                        propertiesMap = emptyMap(),
                        envProvider = { key ->
                            when (key) {
                                "FLAGS_ENV_KEY_DEV" -> "development"
                                "FLAGS_ENV_KEY_PROD" -> "production"
                                else -> null
                            }
                        },
                        allEnvProvider = {
                            mapOf(
                                "FLAGS_ENV_ALIAS_CANARY" to "STAGING",
                                "FLAGS_ENV_ALIAS_PRELIVE" to "PROD",
                            )
                        },
                    )
                val mapper = DefaultEnvEnvironmentKeyMapper.fromConfigSource(source)

                mapper.toFlagEnvironment("canary") shouldBe FlagEnvironment.STAGING
                mapper.toFlagEnvironment("prelive") shouldBe FlagEnvironment.PROD
                mapper.toEnvironmentKey(FlagEnvironment.DEV) shouldBe "development"
                mapper.toEnvironmentKey(FlagEnvironment.PROD) shouldBe "production"
            }
        }

        describe("EnvBootstrapFlagProviderLink with exact flat keys, partial errors, and secret exclusion") {
            it("resolves exact flat wireKeys, typed custom flags, per-flag FLAG_TYPE_MISMATCH, and excludes secrets") {
                val envMap =
                    mapOf(
                        "FEATURE_SSE_ENABLED" to "true",
                        "FEATURE_E2EE_STRICT_AAD_REQUIRED" to "not-a-bool",
                        "FEATURE_CUSTOM_CHECKOUT_BANNER" to "Bienvenido",
                        "FEATURE_CUSTOM_MAX_ROOMS" to "25",
                        "FEATURE_CUSTOM_ALLOWED_REGIONS" to """["co","mx","ar"]""",
                        "FEATURE_CUSTOM_RETRY_POLICY" to """{"max_retries":3,"backoff_ms":250}""",
                        // Secrets & infra variables that MUST never appear in FlagSnapshot
                        "DATABASE_URL" to "jdbc:postgresql://db.internal:5432/prod",
                        "FLYWAY_DATABASE_URL" to "jdbc:postgresql://db.internal:5432/prod",
                        "JWT_JWKS_URL" to "https://auth.internal/certs",
                        "FEATURE_CUSTOM_AUTH_TOKEN" to "super-secret",
                        "FEATURE_CUSTOM_DATABASE_SECRET" to "super-secret",
                        "FEATURE_CUSTOM_JWT_LEAK" to "eyJhbGciOiJIUzI1NiJ9.payload.sig",
                        "FEATURE_CUSTOM_ENVELOPE" to """{"ciphertext":"abc","nonce":"def"}""",
                        "FEATURE_CUSTOM_BEARER" to "Bearer top-secret-token",
                    )
                val configSource =
                    DefaultHierarchicalConfigSource(
                        propertiesMap = emptyMap(),
                        envProvider = envMap::get,
                        allEnvProvider = { envMap },
                    )
                val app =
                    koinApplication {
                        modules(
                            com.miscompras.backend.di
                                .allAppModules(baseConfig()) +
                                module { single<ConfigSource> { configSource } },
                        )
                    }

                try {
                    val evaluator = app.koin.get<FeatureFlagEvaluator>()
                    val bootstrapManager =
                        app.koin.get<ScopedFlagManager>(named(FlagQualifiers.BOOTSTRAP_SCOPED_FLAGS))
                    val backendManager =
                        app.koin.get<ScopedFlagManager>(named(FlagQualifiers.BACKEND_SCOPED_FLAGS))

                    // Exact flat keys without forced prefixes
                    bootstrapManager.isEnabled("sse_realtime_enabled") shouldBe true
                    backendManager.isEnabled("rate_limiting_enabled") shouldBe false
                    backendManager.getString("checkout_banner") shouldBe "Bienvenido"
                    backendManager.getLong("max_rooms") shouldBe 25L
                    backendManager.getJson("allowed_regions", JsonArray(emptyList())) shouldBe
                        JsonArray(listOf(JsonPrimitive("co"), JsonPrimitive("mx"), JsonPrimitive("ar")))
                    backendManager.getJson("retry_policy", JsonObject(emptyMap())) shouldBe
                        JsonObject(mapOf("max_retries" to JsonPrimitive(3), "backoff_ms" to JsonPrimitive(250)))

                    val mobileSnap = bootstrapManager.snapshot()
                    mobileSnap.source shouldBe EnvBootstrapFlagProviderLink.SOURCE_NAME
                    mobileSnap.platform shouldBe FlagPlatform.MOBILE
                    mobileSnap.environment shouldBe FlagEnvironment.DEV
                    mobileSnap.revision.startsWith("env-") shouldBe true

                    // Mixed snapshot: valid flag Resolved + broken boolean Failed (FLAG_TYPE_MISMATCH)
                    mobileSnap.flags["sse_realtime_enabled"].shouldBeInstanceOf<FlagEntry.Resolved>()
                    val brokenEntry =
                        mobileSnap.flags["e2ee_strict_aad_required"].shouldBeInstanceOf<FlagEntry.Failed>()
                    brokenEntry.error.code shouldBe FlagErrorCodes.FLAG_TYPE_MISMATCH
                    brokenEntry.error.details["expected_type"] shouldBe "boolean"
                    brokenEntry.error.details["actual_type"] shouldBe "string"

                    // Mobile allowlist excludes internal backend flags, unallowlisted custom flags, and all secrets
                    mobileSnap.flags shouldContainKey "sse_realtime_enabled"
                    mobileSnap.flags shouldNotContainKey "rate_limiting_enabled"
                    mobileSnap.flags shouldNotContainKey "cache_enabled"
                    mobileSnap.flags shouldNotContainKey "read_replica_routing_enabled"
                    mobileSnap.flags shouldNotContainKey "checkout_banner"
                    mobileSnap.flags shouldNotContainKey "database_url"
                    mobileSnap.flags shouldNotContainKey "flyway_database_url"
                    mobileSnap.flags shouldNotContainKey "jwt_jwks_url"
                    mobileSnap.flags shouldNotContainKey "auth_token"
                    mobileSnap.flags shouldNotContainKey "database_secret"
                    mobileSnap.flags shouldNotContainKey "jwt_leak"
                    mobileSnap.flags shouldNotContainKey "envelope"
                    mobileSnap.flags shouldNotContainKey "bearer"

                    // Backend snapshot also excludes all secrets
                    val backendSnap = backendManager.snapshot()
                    backendSnap.flags shouldNotContainKey "database_url"
                    backendSnap.flags shouldNotContainKey "auth_token"
                    backendSnap.flags shouldNotContainKey "database_secret"
                    backendSnap.flags shouldNotContainKey "jwt_leak"
                    backendSnap.flags shouldNotContainKey "envelope"
                    backendSnap.flags shouldNotContainKey "bearer"

                    // Mismatched context.environment is treated as descriptive metadata (non-blocking)
                    val prodCtxAgainstDevServer =
                        FlagEvaluationContext(platform = FlagPlatform.MOBILE, environment = FlagEnvironment.PROD)
                    val mismatchedSnap = evaluator.evaluateSnapshot(prodCtxAgainstDevServer)
                    mismatchedSnap.environment shouldBe FlagEnvironment.DEV
                    mismatchedSnap.revision shouldBe mobileSnap.revision

                    // DefaultFlagContextValidator rejects sensitive attributes with Ineligible
                    val mobileCtx = FlagEvaluationContext(platform = FlagPlatform.MOBILE, environment = FlagEnvironment.DEV)
                    shouldThrow<FlagAccessException> {
                        evaluator.evaluateSnapshot(mobileCtx.copy(attributes = mapOf("auth_token" to "secret-jwt")))
                    }.error.shouldBeInstanceOf<FlagAccessError.Ineligible>()

                    shouldThrow<FlagAccessException> {
                        evaluator.evaluateBoolean(
                            "sse_realtime_enabled",
                            mobileCtx.copy(attributes = mapOf("payload" to """{"ciphertext":"x","nonce":"y"}""")),
                            false,
                        )
                    }.error.shouldBeInstanceOf<FlagAccessError.Ineligible>()
                } finally {
                    app.close()
                }
            }

            it("preserves @Deprecated DefaultFeatureFlagProvider compatibility alongside deterministic revision") {
                val source = DefaultHierarchicalConfigSource(emptyMap(), { null }, { emptyMap() })
                val mapper = DefaultEnvEnvironmentKeyMapper()
                val linkA = EnvBootstrapFlagProviderLink(baseConfig(), source, mapper)
                val linkB = EnvBootstrapFlagProviderLink(baseConfig(), source, mapper)
                val linkModified =
                    EnvBootstrapFlagProviderLink(
                        baseConfig(
                            featureFlags = mapOf(BackendFeatureFlag.SSE_REALTIME_ENABLED.wireKey to false),
                        ),
                        source,
                        mapper,
                    )

                val ctx = FlagEvaluationContext(platform = FlagPlatform.MOBILE, environment = FlagEnvironment.DEV)
                linkA.evaluateSnapshot(ctx).revision shouldBe linkB.evaluateSnapshot(ctx).revision
                linkA.evaluateSnapshot(ctx).revision shouldNotBe linkModified.evaluateSnapshot(ctx).revision

                @Suppress("DEPRECATION")
                val legacyProvider = DefaultFeatureFlagProvider(baseConfig().featureFlags)
                legacyProvider.isEnabled(BackendFeatureFlag.SSE_REALTIME_ENABLED) shouldBe true
                @Suppress("DEPRECATION")
                val legacyConfig = legacyProvider.toCoreFeatureFlagsConfig()
                legacyConfig.flagsMap shouldContainKey BackendFeatureFlag.SSE_REALTIME_ENABLED.wireKey
                legacyConfig.flagsMap shouldNotContainKey BackendFeatureFlag.RATE_LIMITING_ENABLED.wireKey
            }
        }

        describe("GET /v1/bootstrap/config additive mixed flagSnapshot and StatusPages FlagAccessException mapping") {
            it("returns 200 OK with legacy featureFlags and mixed Resolved/Failed flagSnapshot without failing globally") {
                val tempDir = Files.createTempDirectory("miscompras-flags-bootstrap")
                val dbFile = tempDir.resolve("flags_test.db").toAbsolutePath().toString()
                val config =
                    baseConfig(
                        environment = AppEnvironment.STAGING,
                        dbPath = dbFile,
                        backendBootstrapSecret = "encrypted-backend-secret-v1",
                    )
                val mixedEnvSource =
                    DefaultHierarchicalConfigSource(
                        propertiesMap = emptyMap(),
                        envProvider = { key ->
                            when (key) {
                                "FEATURE_E2EE_STRICT_AAD_REQUIRED" -> "invalid-bool-value"
                                else -> null
                            }
                        },
                        allEnvProvider = { mapOf("DATABASE_URL" to "jdbc:postgresql://secret-host/db") },
                    )

                try {
                    testApplication {
                        application {
                            module(
                                appConfig = config,
                                overrideModules = listOf(module { single<ConfigSource> { mixedEnvSource } }),
                                initializeInfrastructure = true,
                            )
                        }

                        // Default MOBILE request succeeds with 200 OK even when one flag has FLAG_TYPE_MISMATCH
                        val mobileRes = client.get(ApiRoutes.BOOTSTRAP_CONFIG)
                        mobileRes.status shouldBe HttpStatusCode.OK
                        val mobileBody = mobileRes.bodyAsText()
                        mobileBody shouldNotContain "event_type"
                        mobileBody shouldNotContain "secret-host"

                        val mobileDto = json.decodeFromString<BootstrapConfigDto>(mobileBody)
                        @Suppress("DEPRECATION")
                        mobileDto.featureFlags.flagsMap shouldContainKey BackendFeatureFlag.SSE_REALTIME_ENABLED.wireKey

                        val mobileSnapshot = mobileDto.flagSnapshot.shouldNotBeNull()
                        mobileSnapshot.platform shouldBe FlagPlatform.MOBILE
                        mobileSnapshot.environment shouldBe FlagEnvironment.STAGING
                        mobileSnapshot.source shouldBe EnvBootstrapFlagProviderLink.SOURCE_NAME
                        mobileSnapshot.flags["sse_realtime_enabled"].shouldBeInstanceOf<FlagEntry.Resolved>()
                        val failedFlag =
                            mobileSnapshot.flags["e2ee_strict_aad_required"].shouldBeInstanceOf<FlagEntry.Failed>()
                        failedFlag.error.code shouldBe FlagErrorCodes.FLAG_TYPE_MISMATCH
                        failedFlag.error.details["expected_type"] shouldBe FlagValueType.BOOLEAN.wireName
                        mobileSnapshot.flags shouldNotContainKey BackendFeatureFlag.RATE_LIMITING_ENABLED.wireKey
                        mobileSnapshot.flags shouldNotContainKey "database_url"

                        // BACKEND without secret -> 401 Unauthorized StandardErrorResponse
                        val unauthRes = client.get("${ApiRoutes.BOOTSTRAP_CONFIG}?platform=BACKEND")
                        unauthRes.status shouldBe HttpStatusCode.Unauthorized
                        val unauthError = json.decodeFromString<StandardErrorResponse>(unauthRes.bodyAsText())
                        unauthError.code shouldBe FlagErrorCodes.FLAG_UNAUTHORIZED
                        unauthError.category shouldBe ErrorCategory.AUTH

                        // BACKEND with valid secret -> 200 OK including backend-internal flags
                        val backendRes =
                            client.get("${ApiRoutes.BOOTSTRAP_CONFIG}?platform=BACKEND") {
                                header("X-Backend-Bootstrap-Secret", "encrypted-backend-secret-v1")
                            }
                        backendRes.status shouldBe HttpStatusCode.OK
                        val backendDto = json.decodeFromString<BootstrapConfigDto>(backendRes.bodyAsText())
                        val backendSnapshot = backendDto.flagSnapshot.shouldNotBeNull()
                        backendSnapshot.platform shouldBe FlagPlatform.BACKEND
                        backendSnapshot.flags shouldContainKey BackendFeatureFlag.RATE_LIMITING_ENABLED.wireKey

                        // Invalid platform -> 403 Forbidden StandardErrorResponse
                        val invalidRes = client.get("${ApiRoutes.BOOTSTRAP_CONFIG}?platform=UNKNOWN")
                        invalidRes.status shouldBe HttpStatusCode.Forbidden
                        val invalidError = json.decodeFromString<StandardErrorResponse>(invalidRes.bodyAsText())
                        invalidError.code shouldBe FlagErrorCodes.FLAG_INELIGIBLE
                        invalidError.category shouldBe ErrorCategory.AUTH
                    }
                } finally {
                    tempDir.toFile().deleteRecursively()
                }
            }

            it("maps every FlagAccessException variant in StatusPages to exact HTTP status and snake_case StandardErrorResponse") {
                val cases =
                    listOf(
                        Triple(
                            FlagAccessError.Unauthorized(flagKey = "sse_realtime_enabled"),
                            HttpStatusCode.Unauthorized,
                            FlagErrorCodes.FLAG_UNAUTHORIZED,
                        ),
                        Triple(
                            FlagAccessError.Ineligible(flagKey = "sse_realtime_enabled"),
                            HttpStatusCode.Forbidden,
                            FlagErrorCodes.FLAG_INELIGIBLE,
                        ),
                        Triple(
                            FlagAccessError.Offline(flagKey = "sse_realtime_enabled", retryAfterSeconds = 10L),
                            HttpStatusCode.ServiceUnavailable,
                            FlagErrorCodes.FLAG_OFFLINE,
                        ),
                        Triple(
                            FlagAccessError.Timeout(flagKey = "sse_realtime_enabled", retryAfterSeconds = 5L),
                            HttpStatusCode.GatewayTimeout,
                            FlagErrorCodes.FLAG_TIMEOUT,
                        ),
                        Triple(
                            FlagAccessError.ProviderUnavailable(flagKey = "sse_realtime_enabled", retryAfterSeconds = 30L),
                            HttpStatusCode.ServiceUnavailable,
                            FlagErrorCodes.FLAG_PROVIDER_UNAVAILABLE,
                        ),
                    )

                testApplication {
                    application {
                        configureSerialization()
                        configureStatusPages(DefaultErrorHandlerChainFactory().create())
                        routing {
                            cases.forEachIndexed { idx, (error, _, _) ->
                                get("/test/flag-error/$idx") {
                                    throw FlagAccessException(error)
                                }
                            }
                        }
                    }

                    cases.forEachIndexed { idx, (error, expectedStatus, expectedCode) ->
                        val res = client.get("/test/flag-error/$idx")
                        res.status shouldBe expectedStatus
                        val parsed = json.decodeFromString<StandardErrorResponse>(res.bodyAsText())
                        parsed.code shouldBe expectedCode
                        parsed.category shouldBe error.category
                        parsed.retryAfterSeconds shouldBe error.retryAfterSeconds
                        if (error.retryAfterSeconds != null) {
                            res.headers[ApiHeaders.RETRY_AFTER] shouldBe error.retryAfterSeconds.toString()
                        }
                    }
                }
            }

            it("handles FlagAccessException through ErrorHandlerChain directly") {
                val chain = DefaultErrorHandlerChainFactory().create()
                val outcome =
                    chain
                        .handle(
                            FlagAccessException(FlagAccessError.Timeout(flagKey = "sse_realtime_enabled", retryAfterSeconds = 7L)),
                            ErrorHandlingContext(requestId = "req-7", method = "GET", path = "/v1/bootstrap/config"),
                        ).shouldBeInstanceOf<ErrorHandlingOutcome.HttpError>()

                outcome.httpStatus shouldBe 504
                outcome.body.code shouldBe FlagErrorCodes.FLAG_TIMEOUT
                outcome.body.requestId shouldBe "req-7"
                outcome.headers[ApiHeaders.RETRY_AFTER] shouldBe "7"
            }
        }
    })
