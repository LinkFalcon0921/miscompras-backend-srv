package com.miscompras.backend.flags

import com.miscompras.backend.config.DefaultFeatureFlagProvider
import com.miscompras.backend.config.DefaultHierarchicalConfigSource
import com.miscompras.backend.contracts.config.AppConfig
import com.miscompras.backend.contracts.config.AppEnvironment
import com.miscompras.backend.contracts.config.BackendFeatureFlag
import com.miscompras.backend.contracts.config.ConfigSource
import com.miscompras.backend.contracts.config.CorsConfig
import com.miscompras.backend.contracts.config.DatabaseEngineConfig
import com.miscompras.backend.contracts.config.FeatureFlagRuntimeConfig
import com.miscompras.backend.contracts.config.FlagProviderMode
import com.miscompras.backend.contracts.config.JwtConfig
import com.miscompras.backend.contracts.config.RateLimitConfig
import com.miscompras.backend.contracts.config.RedisConfig
import com.miscompras.backend.di.allAppModules
import com.miscompras.backend.errors.DefaultErrorHandlerChainFactory
import com.miscompras.backend.errors.ErrorHandlingContext
import com.miscompras.backend.errors.ErrorHandlingOutcome
import com.miscompras.backend.flags.cache.CachedFlagProviderLink
import com.miscompras.backend.flags.remote.DefaultUnleashHttpFlagClient
import com.miscompras.backend.flags.remote.RemoteFlagClient
import com.miscompras.backend.flags.remote.UnleashFlagProviderLink
import com.miscompras.backend.flags.security.DefaultBackendBootstrapSecretVerifier
import com.miscompras.backend.infrastructure.common.DefaultClockProvider
import com.miscompras.backend.infrastructure.redis.InMemoryCacheStore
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
import com.miscompras.core.contracts.flags.FlagEnvironmentKeyMapper
import com.miscompras.core.contracts.flags.FlagErrorCodes
import com.miscompras.core.contracts.flags.FlagProviderLink
import com.miscompras.core.contracts.flags.FlagValueParser
import com.miscompras.core.contracts.flags.ScopedFlagManager
import com.miscompras.core.models.BootstrapConfigDto
import com.miscompras.core.models.FlagEntry
import com.miscompras.core.models.FlagEnvironment
import com.miscompras.core.models.FlagEvaluationContext
import com.miscompras.core.models.FlagPlatform
import com.miscompras.core.models.FlagSnapshot
import com.miscompras.core.models.FlagValue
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
import io.mockk.every
import io.mockk.mockk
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
            featureFlagRuntime: FeatureFlagRuntimeConfig = FeatureFlagRuntimeConfig(),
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
                featureFlagRuntime = featureFlagRuntime,
            )

        describe("Core 0.7.1 FlagEnvironmentKeyMapper integration via Koin") {
            it("maps default aliases, falls back to DEV for QA/unknown, and applies ConfigSource overrides") {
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
                val app =
                    koinApplication {
                        modules(allAppModules(baseConfig()) + module { single<ConfigSource> { source } })
                    }
                try {
                    val mapper = app.koin.get<FlagEnvironmentKeyMapper>()
                    mapper.toFlagEnvironment("dev") shouldBe FlagEnvironment.DEV
                    mapper.toFlagEnvironment("qa") shouldBe FlagEnvironment.DEV
                    mapper.toFlagEnvironment("canary") shouldBe FlagEnvironment.STAGING
                    mapper.toFlagEnvironment("prelive") shouldBe FlagEnvironment.PROD
                    mapper.toFlagEnvironment("sandbox-ephemeral") shouldBe FlagEnvironment.DEV
                    mapper.toFlagEnvironment(AppEnvironment.QA) shouldBe FlagEnvironment.DEV
                    mapper.toFlagEnvironment(AppEnvironment.STAGING) shouldBe FlagEnvironment.STAGING
                    mapper.toFlagEnvironment(AppEnvironment.PRODUCTION) shouldBe FlagEnvironment.PROD
                    mapper.toEnvironmentKey(FlagEnvironment.DEV) shouldBe "development"
                    mapper.toEnvironmentKey(FlagEnvironment.PROD) shouldBe "production"
                } finally {
                    app.close()
                }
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
                        modules(allAppModules(baseConfig()) + module { single<ConfigSource> { configSource } })
                    }

                try {
                    val evaluator = app.koin.get<FeatureFlagEvaluator>()
                    val bootstrapManager =
                        app.koin.get<ScopedFlagManager>(named(FlagQualifiers.BOOTSTRAP_SCOPED_FLAGS))
                    val backendManager =
                        app.koin.get<ScopedFlagManager>(named(FlagQualifiers.BACKEND_SCOPED_FLAGS))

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

                    mobileSnap.flags["sse_realtime_enabled"].shouldBeInstanceOf<FlagEntry.Resolved>()
                    val brokenEntry =
                        mobileSnap.flags["e2ee_strict_aad_required"].shouldBeInstanceOf<FlagEntry.Failed>()
                    brokenEntry.error.code shouldBe FlagErrorCodes.FLAG_TYPE_MISMATCH
                    brokenEntry.error.details["expected_type"] shouldBe "boolean"
                    brokenEntry.error.details["actual_type"] shouldBe "string"

                    mobileSnap.flags shouldContainKey "sse_realtime_enabled"
                    mobileSnap.flags shouldNotContainKey "rate_limiting_enabled"
                    mobileSnap.flags shouldNotContainKey "cache_enabled"
                    mobileSnap.flags shouldNotContainKey "checkout_banner"
                    mobileSnap.flags shouldNotContainKey "database_url"
                    mobileSnap.flags shouldNotContainKey "auth_token"

                    val prodCtxAgainstDevServer =
                        FlagEvaluationContext(platform = FlagPlatform.MOBILE, environment = FlagEnvironment.PROD)
                    val mismatchedSnap = evaluator.evaluateSnapshot(prodCtxAgainstDevServer)
                    mismatchedSnap.environment shouldBe FlagEnvironment.DEV
                    mismatchedSnap.revision shouldBe mobileSnap.revision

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
                val app = koinApplication { modules(allAppModules(baseConfig())) }
                try {
                    val mapper = app.koin.get<FlagEnvironmentKeyMapper>()
                    val parser = app.koin.get<FlagValueParser>()
                    val linkA = EnvBootstrapFlagProviderLink(baseConfig(), source, mapper, parser)
                    val linkB = EnvBootstrapFlagProviderLink(baseConfig(), source, mapper, parser)
                    val linkModified =
                        EnvBootstrapFlagProviderLink(
                            baseConfig(featureFlags = mapOf(BackendFeatureFlag.SSE_REALTIME_ENABLED.wireKey to false)),
                            source,
                            mapper,
                            parser,
                        )

                    val ctx = FlagEvaluationContext(platform = FlagPlatform.MOBILE, environment = FlagEnvironment.DEV)
                    linkA.evaluateSnapshot(ctx).revision shouldBe linkB.evaluateSnapshot(ctx).revision
                    linkA.evaluateSnapshot(ctx).revision shouldNotBe linkModified.evaluateSnapshot(ctx).revision
                } finally {
                    app.close()
                }

                @Suppress("DEPRECATION")
                val legacyProvider = DefaultFeatureFlagProvider(baseConfig().featureFlags)
                legacyProvider.isEnabled(BackendFeatureFlag.SSE_REALTIME_ENABLED) shouldBe true
                @Suppress("DEPRECATION")
                val legacyConfig = legacyProvider.toCoreFeatureFlagsConfig()
                legacyConfig.flagsMap shouldContainKey BackendFeatureFlag.SSE_REALTIME_ENABLED.wireKey
                legacyConfig.flagsMap shouldNotContainKey BackendFeatureFlag.RATE_LIMITING_ENABLED.wireKey
            }
        }

        describe("0.7.2 Remote Unleash HTTP parser, CoR Cache/Env fallback chain, and multi-token secret rotation") {
            it("parses Unleash Frontend/Client payloads enforcing MOBILE allowlist and secret filtering") {
                val app = koinApplication { modules(allAppModules(baseConfig())) }
                try {
                    val parser = app.koin.get<FlagValueParser>()
                    val client =
                        DefaultUnleashHttpFlagClient(
                            config =
                                FeatureFlagRuntimeConfig(
                                    providerMode = FlagProviderMode.UNLEASH,
                                    remoteApiUrl = "https://flags.example.com/api/frontend",
                                    remoteApiToken = "token-123",
                                ),
                            flagValueParser = parser,
                        )

                    val unleashFrontendJson =
                        """
                        {
                          "toggles": [
                            {"name": "sse_realtime_enabled", "enabled": true},
                            {"name": "rate_limiting_enabled", "enabled": true},
                            {"name": "database_url", "enabled": true},
                            {
                              "name": "e2ee_strict_aad_required",
                              "enabled": true,
                              "variant": {
                                "enabled": true,
                                "payload": {"type": "boolean", "value": "true"}
                              }
                            }
                          ]
                        }
                        """.trimIndent()

                    val mobileCtx = FlagEvaluationContext(platform = FlagPlatform.MOBILE, environment = FlagEnvironment.PROD)
                    val mobileSnap = client.parseUnleashPayload(unleashFrontendJson, mobileCtx)
                    mobileSnap.source shouldBe "unleash"
                    mobileSnap.revision.startsWith("unleash-") shouldBe true
                    mobileSnap.flags shouldContainKey "sse_realtime_enabled"
                    mobileSnap.flags shouldContainKey "e2ee_strict_aad_required"
                    mobileSnap.flags shouldNotContainKey "rate_limiting_enabled"
                    mobileSnap.flags shouldNotContainKey "database_url"

                    val backendCtx = FlagEvaluationContext(platform = FlagPlatform.BACKEND, environment = FlagEnvironment.PROD)
                    val backendSnap = client.parseUnleashPayload(unleashFrontendJson, backendCtx)
                    backendSnap.flags shouldContainKey "rate_limiting_enabled"
                    backendSnap.flags shouldNotContainKey "database_url"
                } finally {
                    app.close()
                }
            }

            it("executes Unleash -> Cache -> EnvBootstrap fallback on Timeout/Offline and short-circuits Unauthorized") {
                val source = DefaultHierarchicalConfigSource(emptyMap(), { null }, { emptyMap() })
                val app = koinApplication { modules(allAppModules(baseConfig())) }
                try {
                    val mapper = app.koin.get<FlagEnvironmentKeyMapper>()
                    val parser = app.koin.get<FlagValueParser>()
                    val envLink = EnvBootstrapFlagProviderLink(baseConfig(), source, mapper, parser)
                    val cacheStore = InMemoryCacheStore(DefaultClockProvider(), maxEntries = 100)
                    val cacheLink = CachedFlagProviderLink(cacheStore, ttlSeconds = 60L)
                    val remoteClient = mockk<RemoteFlagClient>()
                    val remoteLink =
                        UnleashFlagProviderLink(
                            remoteClient = remoteClient,
                            environmentKeyMapper = mapper,
                            onSnapshotFetched = { ctx, snap -> cacheLink.store(ctx, snap) },
                        )
                    val chain = FlagProviderLink.link(remoteLink, cacheLink, envLink)
                    val ctx = FlagEvaluationContext(platform = FlagPlatform.MOBILE, environment = FlagEnvironment.DEV)

                    // 1. Cold cache + remote Timeout -> falls back to env-bootstrap
                    every { remoteClient.fetchSnapshot(ctx, any()) } throws
                        FlagAccessException(FlagAccessError.Timeout(retryAfterSeconds = 5L))
                    chain.evaluateSnapshot(ctx)?.source shouldBe EnvBootstrapFlagProviderLink.SOURCE_NAME

                    // 2. Remote succeeds -> returns unleash snapshot and populates cache
                    val remoteSnap =
                        FlagSnapshot(
                            environment = FlagEnvironment.DEV,
                            platform = FlagPlatform.MOBILE,
                            revision = "unleash-rev-1",
                            flags = mapOf("sse_realtime_enabled" to FlagEntry.Resolved(FlagValue.BooleanValue(false))),
                            source = "unleash",
                        )
                    every { remoteClient.fetchSnapshot(ctx, any()) } returns remoteSnap
                    val fetched = chain.evaluateSnapshot(ctx).shouldNotBeNull()
                    fetched.source shouldBe "unleash"
                    fetched.revision shouldBe "unleash-rev-1"

                    // 3. Subsequent remote Offline -> falls back to warm CacheStore snapshot
                    every { remoteClient.fetchSnapshot(ctx, any()) } throws
                        FlagAccessException(FlagAccessError.Offline(retryAfterSeconds = 10L))
                    val cached = chain.evaluateSnapshot(ctx).shouldNotBeNull()
                    cached.source shouldBe CachedFlagProviderLink.SOURCE_NAME
                    cached.flags["sse_realtime_enabled"] shouldBe FlagEntry.Resolved(FlagValue.BooleanValue(false))

                    // 4. Remote Unauthorized -> short-circuits immediately without falling back to cache/env
                    every { remoteClient.fetchSnapshot(ctx, any()) } throws
                        FlagAccessException(FlagAccessError.Unauthorized())
                    shouldThrow<FlagAccessException> {
                        chain.evaluateSnapshot(ctx)
                    }.error.shouldBeInstanceOf<FlagAccessError.Unauthorized>()
                } finally {
                    app.close()
                }
            }

            it("supports zero-downtime multi-token rotation in DefaultBackendBootstrapSecretVerifier") {
                val verifier = DefaultBackendBootstrapSecretVerifier(listOf("token-old-v1", "token-new-v2"))
                verifier.verifyOrThrow("token-old-v1")
                verifier.verifyOrThrow("token-new-v2")

                shouldThrow<FlagAccessException> {
                    verifier.verifyOrThrow("token-revoked")
                }.error.shouldBeInstanceOf<FlagAccessError.Unauthorized>()

                shouldThrow<FlagAccessException> {
                    verifier.verifyOrThrow(null)
                }.error.shouldBeInstanceOf<FlagAccessError.Unauthorized>()
            }
        }

        describe("GET /v1/bootstrap/config additive mixed flagSnapshot and StatusPages FlagAccessException mapping") {
            it("returns 200 OK with legacy featureFlags, mixed flagSnapshot, and rotated BACKEND secrets") {
                val tempDir = Files.createTempDirectory("miscompras-flags-bootstrap")
                val dbFile = tempDir.resolve("flags_test.db").toAbsolutePath().toString()
                val config =
                    baseConfig(
                        environment = AppEnvironment.STAGING,
                        dbPath = dbFile,
                        backendBootstrapSecret = "legacy-secret-v1",
                        featureFlagRuntime =
                            FeatureFlagRuntimeConfig(
                                backendBootstrapSecrets = listOf("rotated-secret-v2"),
                            ),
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

                        // BACKEND without secret -> 401
                        val unauthRes = client.get("${ApiRoutes.BOOTSTRAP_CONFIG}?platform=BACKEND")
                        unauthRes.status shouldBe HttpStatusCode.Unauthorized
                        val unauthError = json.decodeFromString<StandardErrorResponse>(unauthRes.bodyAsText())
                        unauthError.code shouldBe FlagErrorCodes.FLAG_UNAUTHORIZED
                        unauthError.category shouldBe ErrorCategory.AUTH

                        // BACKEND with legacy secret -> 200 OK
                        val legacyRes =
                            client.get("${ApiRoutes.BOOTSTRAP_CONFIG}?platform=BACKEND") {
                                header(ApiHeaders.BACKEND_BOOTSTRAP_SECRET, "legacy-secret-v1")
                            }
                        legacyRes.status shouldBe HttpStatusCode.OK

                        // BACKEND with rotated secret -> 200 OK including backend-internal flags
                        val rotatedRes =
                            client.get(ApiRoutes.BOOTSTRAP_CONFIG) {
                                header(ApiHeaders.FLAG_PLATFORM, "BACKEND")
                                header(ApiHeaders.BACKEND_BOOTSTRAP_SECRET, "rotated-secret-v2")
                            }
                        rotatedRes.status shouldBe HttpStatusCode.OK
                        val backendDto = json.decodeFromString<BootstrapConfigDto>(rotatedRes.bodyAsText())
                        val backendSnapshot = backendDto.flagSnapshot.shouldNotBeNull()
                        backendSnapshot.platform shouldBe FlagPlatform.BACKEND
                        backendSnapshot.flags shouldContainKey BackendFeatureFlag.RATE_LIMITING_ENABLED.wireKey

                        // Invalid platform -> 403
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
