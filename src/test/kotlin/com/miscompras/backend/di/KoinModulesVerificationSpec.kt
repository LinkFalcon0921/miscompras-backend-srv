package com.miscompras.backend.di

import com.miscompras.backend.contracts.cache.CacheStore
import com.miscompras.backend.contracts.common.ClockProvider
import com.miscompras.backend.contracts.common.IdGenerator
import com.miscompras.backend.contracts.config.AppConfig
import com.miscompras.backend.contracts.config.AppEnvironment
import com.miscompras.backend.contracts.config.CorsConfig
import com.miscompras.backend.contracts.config.DatabaseEngineConfig
import com.miscompras.backend.contracts.config.FeatureFlagKeys
import com.miscompras.backend.contracts.config.FlagKeyMapper
import com.miscompras.backend.contracts.config.FlagResilienceCache
import com.miscompras.backend.contracts.config.JwtConfig
import com.miscompras.backend.contracts.config.JwtMode
import com.miscompras.backend.contracts.config.RateLimitConfig
import com.miscompras.backend.contracts.config.RedisConfig
import com.miscompras.backend.contracts.config.StickyFallbackPolicy
import com.miscompras.backend.contracts.domain.CardRepository
import com.miscompras.backend.contracts.domain.CardService
import com.miscompras.backend.contracts.domain.IdempotencyCoordinator
import com.miscompras.backend.contracts.domain.IdempotencyStore
import com.miscompras.backend.contracts.domain.InviteRepository
import com.miscompras.backend.contracts.domain.InviteService
import com.miscompras.backend.contracts.domain.MemberRepository
import com.miscompras.backend.contracts.domain.MemberService
import com.miscompras.backend.contracts.domain.RoomRepository
import com.miscompras.backend.contracts.domain.RoomService
import com.miscompras.backend.contracts.domain.RoomSnapshotService
import com.miscompras.backend.contracts.domain.SettlementRepository
import com.miscompras.backend.contracts.domain.SettlementService
import com.miscompras.backend.contracts.domain.TimelineRepository
import com.miscompras.backend.contracts.domain.TimelineService
import com.miscompras.backend.contracts.health.HealthCheckPort
import com.miscompras.backend.contracts.persistence.DatabaseLifecycle
import com.miscompras.backend.contracts.persistence.DatabaseProvider
import com.miscompras.backend.contracts.persistence.TransactionRunner
import com.miscompras.backend.contracts.realtime.RealtimePublisherPort
import com.miscompras.backend.contracts.realtime.RoomEventBroadcaster
import com.miscompras.backend.contracts.realtime.RoomRealtimeService
import com.miscompras.backend.contracts.security.DistributedRateLimitStore
import com.miscompras.backend.contracts.security.TokenService
import com.miscompras.backend.contracts.security.TokenVerifier
import com.miscompras.backend.contracts.validation.ZeroKnowledgeGuard
import com.miscompras.backend.errors.ErrorHandlerChainFactory
import com.miscompras.backend.errors.ErrorHandlingContext
import com.miscompras.backend.errors.ErrorHandlingOutcome
import com.miscompras.backend.flags.FlagQualifiers
import com.miscompras.backend.flags.security.BackendBootstrapSecretVerifier
import com.miscompras.backend.infrastructure.redis.InMemoryCacheStore
import com.miscompras.backend.infrastructure.redis.InMemoryIdempotencyStore
import com.miscompras.backend.infrastructure.redis.InMemoryRateLimitStore
import com.miscompras.backend.infrastructure.redis.InMemoryRoomEventBroadcaster
import com.miscompras.backend.infrastructure.security.DefaultJwksJwtVerifierProvider
import com.miscompras.backend.infrastructure.security.DefaultJwksTokenVerifier
import com.miscompras.backend.infrastructure.security.DefaultJwtTokenService
import com.miscompras.backend.infrastructure.security.JwtVerifierProvider
import com.miscompras.core.contracts.ErrorHandlerChainLink
import com.miscompras.core.contracts.domain.AccessPolicy
import com.miscompras.core.contracts.domain.EnvelopeValidator
import com.miscompras.core.contracts.domain.LifecyclePolicyValidator
import com.miscompras.core.contracts.domain.OfflineReconciler
import com.miscompras.core.contracts.domain.RoomStateMachine
import com.miscompras.core.contracts.flags.FeatureFlagEvaluator
import com.miscompras.core.contracts.flags.FlagContextValidator
import com.miscompras.core.contracts.flags.FlagEnvironmentKeyMapper
import com.miscompras.core.contracts.flags.FlagProviderLink
import com.miscompras.core.contracts.flags.FlagValueParser
import com.miscompras.core.contracts.flags.ScopedFlagManager
import com.miscompras.core.contracts.flags.ScopedFlagManagerFactory
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.koin.core.qualifier.named
import org.koin.dsl.koinApplication

class KoinModulesVerificationSpec :
    DescribeSpec({
        fun testAppConfig(
            cacheEnabled: Boolean = false,
            sseEnabled: Boolean = false,
            jwtConfig: JwtConfig = JwtConfig("a".repeat(32), "issuer", "audience"),
        ) = AppConfig(
            environment = AppEnvironment.LOCAL,
            port = 8080,
            logLevel = "INFO",
            database =
                DatabaseEngineConfig.Postgres(
                    primaryUrl = "jdbc:postgresql://localhost:5432/miscompras",
                    user = "postgres",
                    password = "secret",
                ),
            redis = RedisConfig(enabled = false),
            jwt = jwtConfig,
            cors = CorsConfig(listOf("http://localhost:3000")),
            rateLimit = RateLimitConfig(120),
            featureFlags =
                mapOf(
                    FeatureFlagKeys.CACHE_ENABLED.propertyKey.lowercase() to cacheEnabled,
                    FeatureFlagKeys.SSE_REALTIME_ENABLED.propertyKey.lowercase() to sseEnabled,
                ),
        )

        describe("Koin Composition Root (allAppModules)") {
            it("resolves all Ring 0, Ring 1, Security and Core Domain bindings cleanly with NoOp adapters when flags are disabled") {
                val app =
                    koinApplication {
                        modules(allAppModules(testAppConfig(cacheEnabled = false, sseEnabled = false)))
                    }
                val koin = app.koin

                koin.get<ClockProvider>()
                koin.get<IdGenerator>()
                koin.get<FlagValueParser>()
                koin.get<FlagEnvironmentKeyMapper>()
                koin.get<BackendBootstrapSecretVerifier>()
                koin.get<FlagProviderLink>()
                koin.get<FlagContextValidator>()
                koin.get<FeatureFlagEvaluator>()
                koin.get<ScopedFlagManagerFactory>()
                koin.get<ScopedFlagManager>(named(FlagQualifiers.BOOTSTRAP_SCOPED_FLAGS))
                koin.get<ScopedFlagManager>(named(FlagQualifiers.BACKEND_SCOPED_FLAGS))
                koin.get<FlagKeyMapper>()
                koin.get<StickyFallbackPolicy>()
                koin.get<FlagResilienceCache>()
                koin.get<ZeroKnowledgeGuard>()
                koin.get<LifecyclePolicyValidator>()
                koin.get<EnvelopeValidator>()
                koin.get<AccessPolicy>()
                koin.get<OfflineReconciler>()
                koin.get<RoomStateMachine>()
                koin.get<TokenService>().shouldBeInstanceOf<DefaultJwtTokenService>()
                koin.get<JwtVerifierProvider>().shouldBeInstanceOf<DefaultJwtTokenService>()
                koin.get<RealtimePublisherPort>()
                koin.get<RoomRealtimeService>()
                koin.get<RoomRepository>()
                koin.get<MemberRepository>()
                koin.get<InviteRepository>()
                koin.get<CardRepository>()
                koin.get<TimelineRepository>()
                koin.get<SettlementRepository>()
                koin.get<RoomService>()
                koin.get<RoomSnapshotService>()
                koin.get<MemberService>()
                koin.get<InviteService>()
                koin.get<CardService>()
                koin.get<TimelineService>()
                koin.get<SettlementService>()

                val dbProvider = koin.get<DatabaseProvider>()
                dbProvider shouldBe koin.get<DatabaseLifecycle>()
                dbProvider shouldBe koin.get<TransactionRunner>()

                koin.get<CacheStore>().shouldBeInstanceOf<InMemoryCacheStore>()
                koin.get<IdempotencyStore>().shouldBeInstanceOf<InMemoryIdempotencyStore>()
                koin.get<RoomEventBroadcaster>().shouldBeInstanceOf<InMemoryRoomEventBroadcaster>()
                koin.get<DistributedRateLimitStore>().shouldBeInstanceOf<InMemoryRateLimitStore>()
                koin.get<IdempotencyCoordinator>()
                koin.get<ErrorHandlerChainFactory>()
                koin.get<ErrorHandlerChainLink<ErrorHandlingContext, ErrorHandlingOutcome>>()

                val health = koin.get<HealthCheckPort>().checkReadiness()
                health.isReady.shouldBeFalse() // DB not initialized yet, Cache NoOp is Healthy
                health.components.size shouldBe 2

                app.close()
            }

            it("registers DefaultJwksJwtVerifierProvider and UnsupportedJwksTokenService when JWT_MODE=jwks") {
                val jwksConfig =
                    JwtConfig(
                        mode = JwtMode.JWKS,
                        jwksUrl = "https://auth.miscompras.example.com/auth/v1/oidc/certs",
                        issuer = "https://auth.miscompras.example.com/auth/v1",
                        audience = "miscompras-api",
                    )
                val app =
                    koinApplication {
                        modules(allAppModules(testAppConfig(jwtConfig = jwksConfig)))
                    }
                val koin = app.koin

                koin.get<JwtVerifierProvider>().shouldBeInstanceOf<DefaultJwksJwtVerifierProvider>()
                koin.get<TokenVerifier>().shouldBeInstanceOf<DefaultJwksTokenVerifier>()

                app.close()
            }
        }
    })
