package com.miscompras.backend.flags

import com.miscompras.backend.config.DefaultEnvConfigLoader
import com.miscompras.backend.config.DefaultHierarchicalConfigSource
import com.miscompras.backend.contracts.config.BackendFeatureFlag
import com.miscompras.backend.contracts.config.ConfigValidationException
import com.miscompras.backend.contracts.config.FlagFailureKind
import com.miscompras.backend.contracts.config.FlagProviderKind
import com.miscompras.backend.flags.cache.DefaultFlagResilienceCache
import com.miscompras.backend.flags.remote.DefaultGrowthBookStubFlagProviderLink
import com.miscompras.core.contracts.flags.FlagAccessError
import com.miscompras.core.contracts.flags.FlagAccessException
import com.miscompras.core.contracts.flags.FlagProviderLink
import com.miscompras.core.models.FlagEnvironment
import com.miscompras.core.models.FlagEvaluationContext
import com.miscompras.core.models.FlagPlatform
import com.miscompras.core.models.FlagSnapshot
import com.miscompras.core.models.FlagValue
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

class ResilientFlagPipelineSpec :
    DescribeSpec({
        fun baseEnv(): Map<String, String> =
            mapOf(
                "APP_ENV" to "dev",
                "DATABASE_ENGINE" to "TURSO_LIBSQL",
                "DATABASE_URL" to "file:./test-resilient-pipeline.db",
                "JWT_SECRET" to "super-secret-jwt-key-32-chars-minimum!",
                "JWT_ISSUER" to "https://auth.miscompras.local",
                "JWT_AUDIENCE" to "miscompras-api",
                "CORS_ALLOWED_ORIGINS" to "http://localhost:3000",
            )

        describe("DefaultFlagKeyMapper") {
            val mapper = DefaultFlagKeyMapper()

            it("maps MOBILE to snake_case / FEATURE_* and BACKEND to dot-separated / SERVER_FEATURE_*") {
                mapper.toProviderKey("feature.is_rauthy_login", FlagPlatform.MOBILE) shouldBe "is_rauthy_login"
                mapper.toEnvKey("is_rauthy_login", FlagPlatform.MOBILE) shouldBe "FEATURE_IS_RAUTHY_LOGIN"
                mapper.fromEnvKey("FEATURE_IS_RAUTHY_LOGIN", FlagPlatform.MOBILE) shouldBe "is_rauthy_login"

                mapper.toProviderKey("feature.rauthy.login.enabled", FlagPlatform.BACKEND) shouldBe "rauthy.login.enabled"
                mapper.toEnvKey("rauthy.login.enabled", FlagPlatform.BACKEND) shouldBe "SERVER_FEATURE_RAUTHY_LOGIN_ENABLED"
                mapper.fromEnvKey("SERVER_FEATURE_RAUTHY_LOGIN_ENABLED", FlagPlatform.BACKEND) shouldBe "rauthy.login.enabled"

                mapper.canonicalKeyFor(BackendFeatureFlag.AUTH_RAUTHY_OIDC_ENABLED, FlagPlatform.MOBILE) shouldBe
                    "auth_rauthy_oidc_enabled"
                mapper.canonicalKeyFor(BackendFeatureFlag.AUTH_RAUTHY_OIDC_ENABLED, FlagPlatform.BACKEND) shouldBe
                    "auth.rauthy.enabled"
            }
        }

        describe("DefaultStickyFallbackPolicy") {
            it("tracks SEARCH_ERROR and NOT_FOUND cooldowns independently and clears on recovery") {
                val policy = DefaultStickyFallbackPolicy(searchErrorDelayMs = 30_000L, notFoundDelayMs = 1_800_000L, maxEntries = 4)
                val now = 1_000_000L

                policy.recordOutcome(FlagPlatform.MOBILE, FlagProviderKind.UNLEASH, "is_rauthy_login", FlagFailureKind.SEARCH_ERROR, now)
                policy.shouldSkip(FlagPlatform.MOBILE, FlagProviderKind.UNLEASH, "is_rauthy_login", now + 10_000L).shouldBeTrue()
                policy.shouldSkip(FlagPlatform.MOBILE, FlagProviderKind.UNLEASH, "is_rauthy_login", now + 31_000L).shouldBeFalse()

                policy.recordOutcome(FlagPlatform.MOBILE, FlagProviderKind.UNLEASH, "missing_flag", FlagFailureKind.NOT_FOUND, now)
                policy.remainingCooldownMs(FlagPlatform.MOBILE, FlagProviderKind.UNLEASH, "missing_flag", now + 60_000L) shouldBe 1_740_000L

                policy.recordOutcome(FlagPlatform.MOBILE, FlagProviderKind.UNLEASH, "missing_flag", null, now + 60_000L)
                policy.shouldSkip(FlagPlatform.MOBILE, FlagProviderKind.UNLEASH, "missing_flag", now + 60_001L).shouldBeFalse()
            }
        }

        describe("DefaultResilientFlagProviderChain & GrowthBook stub & Pre-expiry revalidation") {
            it("skips GrowthBook stub, falls back through chain, and respects <= 2m pre-expiry revalidation") {
                val clock = MutableSimulationClock(1_000_000L)
                val keyMapper = DefaultFlagKeyMapper()
                val safetyPolicy = DefaultFlagSafetyPolicy()
                val stickyPolicy = DefaultStickyFallbackPolicy(searchErrorDelayMs = 300_000L, notFoundDelayMs = 1_800_000L)
                val resilienceCache = DefaultFlagResilienceCache(ttlMs = 600_000L, maxEntries = 32, preExpiryRevalidateMs = 120_000L)
                val growthBookStub = DefaultGrowthBookStubFlagProviderLink(DefaultFlagRevisionHasher())

                var primaryCalls = 0
                var failPrimary = false
                val primaryProvider =
                    object : FlagProviderLink {
                        override val sourceName: String = "unleash"

                        override fun evaluate(
                            key: String,
                            context: FlagEvaluationContext,
                        ): FlagValue? {
                            primaryCalls++
                            if (failPrimary) {
                                throw FlagAccessException(FlagAccessError.Timeout(retryAfterSeconds = 5L))
                            }
                            return FlagValue.BooleanValue(true)
                        }

                        override fun evaluateSnapshot(context: FlagEvaluationContext): FlagSnapshot? = null
                    }

                val chain =
                    DefaultResilientFlagProviderChain(
                        platform = FlagPlatform.MOBILE,
                        orderedProviders =
                            listOf(
                                FlagProviderKind.UNLEASH to primaryProvider,
                                FlagProviderKind.GROWTHBOOK to growthBookStub,
                            ),
                        keyMapper = keyMapper,
                        stickyPolicy = stickyPolicy,
                        resilienceCache = resilienceCache,
                        flagSafetyPolicy = safetyPolicy,
                        clockProvider = clock,
                    )

                val ctx = FlagEvaluationContext(platform = FlagPlatform.MOBILE, environment = FlagEnvironment.DEV)
                // 1. Primary succeeds and populates resilience cache
                chain.evaluate("is_rauthy_login", ctx) shouldBe FlagValue.BooleanValue(true)
                primaryCalls shouldBe 1

                // 2. Primary fails -> remaining cooldown is 5m (> 2m) -> resilience cache serves value
                failPrimary = true
                chain.evaluate("is_rauthy_login", ctx) shouldBe FlagValue.BooleanValue(true)
                primaryCalls shouldBe 2

                // 3. Advance 3m30s -> remaining cooldown is 90s (<= 2m) -> cache bypassed for revalidation
                clock.advanceSeconds(210L)
                val minRem = stickyPolicy.minRemainingCooldownMs(FlagPlatform.MOBILE, "is_rauthy_login", clock.nowEpochMillis())
                resilienceCache
                    .getIfValid(
                        FlagPlatform.MOBILE,
                        "is_rauthy_login",
                        safetyPolicy.buildSafeContextKey(ctx),
                        minRem,
                        clock.nowEpochMillis(),
                    ).shouldBeNull()

                // 4. Advance past 5m -> primary probed again and recovers
                failPrimary = false
                clock.advanceSeconds(100L)
                chain.evaluate("is_rauthy_login", ctx) shouldBe FlagValue.BooleanValue(true)
                primaryCalls shouldBe 3
                resilienceCache.close()
            }
        }

        describe("RuntimePolicySectionLoader dual-chain & delay parsing") {
            it("parses FLAG_PROVIDERS, SERVER_FLAG_PROVIDERS, and split delays, and rejects growthbook in SERVER_FLAG_PROVIDERS") {
                val env =
                    baseEnv() +
                        mapOf(
                            "FLAG_PROVIDERS" to "growthbook,env",
                            "SERVER_FLAG_PROVIDERS" to "env",
                            "FLAG_PROVIDER_SEARCH_ERROR_DELAY" to "45s",
                            "FLAG_PROVIDER_NOT_FOUND_DELAY" to "2h",
                        )
                val config =
                    DefaultEnvConfigLoader(
                        DefaultHierarchicalConfigSource(emptyMap(), { env[it] }, { env }),
                    ).load()

                config.featureFlagRuntime.clientProviders shouldBe listOf(FlagProviderKind.GROWTHBOOK, FlagProviderKind.ENV)
                config.featureFlagRuntime.serverProviders shouldBe listOf(FlagProviderKind.ENV)
                config.featureFlagRuntime.searchErrorDelayMs shouldBe 45_000L
                config.featureFlagRuntime.notFoundDelayMs shouldBe 7_200_000L

                val badEnv = baseEnv() + mapOf("SERVER_FLAG_PROVIDERS" to "growthbook,env")
                val ex =
                    shouldThrow<ConfigValidationException> {
                        DefaultEnvConfigLoader(
                            DefaultHierarchicalConfigSource(emptyMap(), { badEnv[it] }, { badEnv }),
                        ).load()
                    }
                ex.message.shouldContain("SERVER_FLAG_PROVIDERS")
            }

            it("parses CLIENT_UNLEASH_* and SERVER_UNLEASH_* independently without fallback") {
                val env =
                    baseEnv() +
                        mapOf(
                            "FLAG_PROVIDERS" to "unleash,env",
                            "SERVER_FLAG_PROVIDERS" to "unleash,env",
                            "CLIENT_UNLEASH_ENABLED" to "true",
                            "CLIENT_UNLEASH_API_URL" to "https://client-unleash.example.com/api/",
                            "CLIENT_UNLEASH_API_TOKEN" to "client-token",
                            "CLIENT_UNLEASH_APP_NAME" to "miscompras-mobile",
                            "SERVER_UNLEASH_ENABLED" to "true",
                            "SERVER_UNLEASH_API_URL" to "https://server-unleash.example.com/api/",
                            "SERVER_UNLEASH_API_TOKEN" to "server-token",
                            "SERVER_UNLEASH_APP_NAME" to "miscompras-server",
                        )
                val config =
                    DefaultEnvConfigLoader(
                        DefaultHierarchicalConfigSource(emptyMap(), { env[it] }, { env }),
                    ).load()

                config.featureFlagRuntime.clientUnleash.apiUrl shouldBe "https://client-unleash.example.com/api/"
                config.featureFlagRuntime.clientUnleash.appName shouldBe "miscompras-mobile"
                config.featureFlagRuntime.serverUnleash.apiUrl shouldBe "https://server-unleash.example.com/api/"
                config.featureFlagRuntime.serverUnleash.appName shouldBe "miscompras-server"

                // Missing SERVER_UNLEASH_API_URL must fail fast even if CLIENT_UNLEASH_API_URL is set
                val missingServerUrlEnv = env - "SERVER_UNLEASH_API_URL"
                shouldThrow<ConfigValidationException> {
                    DefaultEnvConfigLoader(
                        DefaultHierarchicalConfigSource(emptyMap(), { missingServerUrlEnv[it] }, { missingServerUrlEnv }),
                    ).load()
                }.message.shouldContain("SERVER_UNLEASH_API_URL")
            }
        }
    })
