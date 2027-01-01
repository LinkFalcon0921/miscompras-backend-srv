package com.miscompras.backend.di

import com.miscompras.backend.application.services.DefaultAnonymousSessionCleanupJob
import com.miscompras.backend.application.services.DefaultAnonymousSessionExpirationHandler
import com.miscompras.backend.application.services.DefaultAnonymousSessionService
import com.miscompras.backend.application.services.DefaultAnonymousSessionSseMonitor
import com.miscompras.backend.application.services.DefaultAnonymousSessionTtlPolicy
import com.miscompras.backend.application.services.DefaultAnonymousSessionTtlUpgradeHook
import com.miscompras.backend.application.services.DefaultCardEditLockService
import com.miscompras.backend.application.services.DefaultCardService
import com.miscompras.backend.application.services.DefaultInviteService
import com.miscompras.backend.application.services.DefaultMemberService
import com.miscompras.backend.application.services.DefaultRauthyOidcAuthService
import com.miscompras.backend.application.services.DefaultRealtimePublisher
import com.miscompras.backend.application.services.DefaultRoomRealtimeService
import com.miscompras.backend.application.services.DefaultRoomService
import com.miscompras.backend.application.services.DefaultRoomSnapshotService
import com.miscompras.backend.application.services.DefaultSettlementService
import com.miscompras.backend.application.services.DefaultTimelineService
import com.miscompras.backend.contracts.auth.AnonymousSessionCleanupJob
import com.miscompras.backend.contracts.auth.AnonymousSessionExpirationHandler
import com.miscompras.backend.contracts.auth.AnonymousSessionService
import com.miscompras.backend.contracts.auth.AnonymousSessionTtlPolicy
import com.miscompras.backend.contracts.auth.AnonymousSessionTtlUpgradeHook
import com.miscompras.backend.contracts.auth.AuthIdentityPort
import com.miscompras.backend.contracts.auth.OidcAuthClient
import com.miscompras.backend.contracts.auth.OidcStateStore
import com.miscompras.backend.contracts.auth.PkceProvider
import com.miscompras.backend.contracts.auth.RauthyOidcAuthService
import com.miscompras.backend.contracts.config.AppConfig
import com.miscompras.backend.contracts.config.BackendFeatureFlag
import com.miscompras.backend.contracts.config.JwtMode
import com.miscompras.backend.contracts.config.RauthyOidcConfig
import com.miscompras.backend.contracts.domain.CardService
import com.miscompras.backend.contracts.domain.InviteService
import com.miscompras.backend.contracts.domain.MemberService
import com.miscompras.backend.contracts.domain.RoomService
import com.miscompras.backend.contracts.domain.RoomSnapshotService
import com.miscompras.backend.contracts.domain.SettlementService
import com.miscompras.backend.contracts.domain.TimelineService
import com.miscompras.backend.contracts.realtime.CardEditLockService
import com.miscompras.backend.contracts.realtime.RealtimePublisherPort
import com.miscompras.backend.contracts.realtime.RoomRealtimeService
import com.miscompras.backend.contracts.security.TokenIssuer
import com.miscompras.backend.flags.toFlagEnvironment
import com.miscompras.backend.infrastructure.auth.rauthy.DefaultPkceProvider
import com.miscompras.backend.infrastructure.auth.rauthy.DefaultRauthyOidcClient
import com.miscompras.backend.infrastructure.auth.rauthy.DefaultValkeyOidcStateStore
import com.miscompras.core.contracts.flags.FeatureFlagEvaluator
import com.miscompras.core.contracts.flags.FlagEnvironmentKeyMapper
import com.miscompras.core.models.FlagEvaluationContext
import com.miscompras.core.models.FlagPlatform
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import org.koin.dsl.binds
import org.koin.dsl.module

val domainModule =
    module {
        single<RealtimePublisherPort> {
            DefaultRealtimePublisher(
                roomEventBroadcaster = get(),
            )
        }
        single<AnonymousSessionTtlUpgradeHook> {
            val appConfig = get<AppConfig>()
            val flagEvaluator = get<FeatureFlagEvaluator>()
            val envKeyMapper = get<FlagEnvironmentKeyMapper>()
            val backendContext =
                FlagEvaluationContext(
                    platform = FlagPlatform.BACKEND,
                    environment = envKeyMapper.toFlagEnvironment(appConfig.environment),
                )
            DefaultAnonymousSessionTtlUpgradeHook(
                transactionRunner = get(),
                deviceBindingStore = get(),
                anonymousAuthConfig = appConfig.anonymousAuth,
                ttlPolicy = get(),
                clockProvider = get(),
                isDynamicTtlEnabled = {
                    flagEvaluator.evaluateBoolean(
                        key = BackendFeatureFlag.AUTH_ANONYMOUS_DYNAMIC_TTL_ENABLED.propertyKey,
                        context = backendContext,
                        defaultValue = BackendFeatureFlag.AUTH_ANONYMOUS_DYNAMIC_TTL_ENABLED.defaultEnabled,
                    )
                },
            )
        }
        single<RoomService> {
            DefaultRoomService(
                transactionRunner = get(),
                roomRepository = get(),
                memberRepository = get(),
                timelineRepository = get(),
                zeroKnowledgeGuard = get(),
                lifecyclePolicyValidator = get(),
                clockProvider = get(),
                idGenerator = get(),
                realtimePublisher = get(),
                ttlUpgradeHook = get(),
            )
        }
        single<MemberService> {
            DefaultMemberService(
                transactionRunner = get(),
                memberRepository = get(),
                clockProvider = get(),
                realtimePublisher = get(),
            )
        }
        single<InviteService> {
            DefaultInviteService(
                transactionRunner = get(),
                inviteRepository = get(),
                memberRepository = get(),
                roomRepository = get(),
                timelineRepository = get(),
                zeroKnowledgeGuard = get(),
                clockProvider = get(),
                idGenerator = get(),
                realtimePublisher = get(),
                ttlUpgradeHook = get(),
            )
        }
        single<CardService> {
            DefaultCardService(
                transactionRunner = get(),
                cardRepository = get(),
                roomRepository = get(),
                memberRepository = get(),
                timelineRepository = get(),
                zeroKnowledgeGuard = get(),
                lifecyclePolicyValidator = get(),
                clockProvider = get(),
                idGenerator = get(),
                realtimePublisher = get(),
            )
        }
        single<TimelineService> {
            DefaultTimelineService(
                transactionRunner = get(),
                timelineRepository = get(),
                memberRepository = get(),
            )
        }
        single<SettlementService> {
            DefaultSettlementService(
                transactionRunner = get(),
                settlementRepository = get(),
                roomRepository = get(),
                memberRepository = get(),
                timelineRepository = get(),
                zeroKnowledgeGuard = get(),
                clockProvider = get(),
                idGenerator = get(),
                realtimePublisher = get(),
            )
        }
        single<CardEditLockService> {
            DefaultCardEditLockService(
                roomEventBroadcaster = get(),
                clockProvider = get(),
            )
        }
        single<AnonymousSessionTtlPolicy> { DefaultAnonymousSessionTtlPolicy() }
        single<DefaultAnonymousSessionSseMonitor> {
            DefaultAnonymousSessionSseMonitor(
                ttlPolicy = get(),
                clockProvider = get(),
            )
        }
        single<AnonymousSessionExpirationHandler> {
            DefaultAnonymousSessionExpirationHandler(
                transactionRunner = get(),
                roomRepository = get(),
                memberRepository = get(),
                cardEditLockService = get(),
            )
        }
        single<RoomRealtimeService> {
            DefaultRoomRealtimeService(
                transactionRunner = get(),
                roomRepository = get(),
                memberRepository = get(),
                timelineService = get(),
                roomEventBroadcaster = get(),
                sseConfig = get<AppConfig>().sse,
                clockProvider = get(),
                cardEditLockService = get(),
                deviceBindingStore = get(),
                ttlPolicy = get(),
                sessionSseMonitor = get(),
            )
        }
        single<RoomSnapshotService> {
            DefaultRoomSnapshotService(
                transactionRunner = get(),
                roomRepository = get(),
                memberRepository = get(),
                cardRepository = get(),
                settlementRepository = get(),
                clockProvider = get(),
            )
        }
        single<AnonymousSessionCleanupJob> {
            DefaultAnonymousSessionCleanupJob(
                transactionRunner = get(),
                deviceBindingStore = get(),
                anonymousAuthConfig = get<AppConfig>().anonymousAuth,
                clockProvider = get(),
                expirationHandler = get(),
            )
        }
        single<AnonymousSessionService> {
            val appConfig = get<AppConfig>()
            val flagEvaluator = get<FeatureFlagEvaluator>()
            val envKeyMapper = get<FlagEnvironmentKeyMapper>()
            val backendContext =
                FlagEvaluationContext(
                    platform = FlagPlatform.BACKEND,
                    environment = envKeyMapper.toFlagEnvironment(appConfig.environment),
                )
            val issuer =
                if (appConfig.jwt.mode == JwtMode.HMAC) {
                    get<TokenIssuer>()
                } else {
                    null
                }
            DefaultAnonymousSessionService(
                transactionRunner = get(),
                deviceBindingStore = get(),
                tokenIssuer = issuer,
                anonymousAuthConfig = appConfig.anonymousAuth,
                ttlPolicy = get(),
                clockProvider = get(),
                idGenerator = get(),
                isAnonymousAuthEnabled = {
                    flagEvaluator.evaluateBoolean(
                        key = BackendFeatureFlag.AUTH_ANONYMOUS_ENABLED.propertyKey,
                        context = backendContext,
                        defaultValue = BackendFeatureFlag.AUTH_ANONYMOUS_ENABLED.defaultEnabled,
                    )
                },
                jwtExpirationSeconds = appConfig.jwt.expirationSeconds,
                rateLimitStore = get(),
                rateLimitWindowSeconds = appConfig.rateLimit.refillPeriodSeconds,
                isRateLimitingEnabled = {
                    flagEvaluator.evaluateBoolean(
                        key = BackendFeatureFlag.RATE_LIMIT_ENABLED.propertyKey,
                        context = backendContext,
                        defaultValue = BackendFeatureFlag.RATE_LIMIT_ENABLED.defaultEnabled,
                    )
                },
                isDynamicTtlEnabled = {
                    flagEvaluator.evaluateBoolean(
                        key = BackendFeatureFlag.AUTH_ANONYMOUS_DYNAMIC_TTL_ENABLED.propertyKey,
                        context = backendContext,
                        defaultValue = BackendFeatureFlag.AUTH_ANONYMOUS_DYNAMIC_TTL_ENABLED.defaultEnabled,
                    )
                },
            )
        } binds arrayOf(AuthIdentityPort::class)
        single<PkceProvider> { DefaultPkceProvider() }
        single<OidcStateStore> {
            DefaultValkeyOidcStateStore(
                cacheStore = get(),
                cacheKeyBuilder = get(),
            )
        }
        single<OidcAuthClient> {
            val rauthyConfig = get<RauthyOidcConfig>()
            val httpClient =
                HttpClient(CIO) {
                    install(HttpTimeout) {
                        connectTimeoutMillis = rauthyConfig.httpConnectTimeoutMs
                        requestTimeoutMillis = rauthyConfig.httpRequestTimeoutMs
                        socketTimeoutMillis = rauthyConfig.httpRequestTimeoutMs
                    }
                }
            DefaultRauthyOidcClient(
                config = rauthyConfig,
                httpClient = httpClient,
            )
        }
        single<RauthyOidcAuthService> {
            val appConfig = get<AppConfig>()
            val flagEvaluator = get<FeatureFlagEvaluator>()
            val envKeyMapper = get<FlagEnvironmentKeyMapper>()
            val backendContext =
                FlagEvaluationContext(
                    platform = FlagPlatform.BACKEND,
                    environment = envKeyMapper.toFlagEnvironment(appConfig.environment),
                )
            DefaultRauthyOidcAuthService(
                config = get<RauthyOidcConfig>(),
                stateStore = get(),
                oidcClient = get(),
                authProviderManager = get(),
                clockProvider = get(),
                isRauthyOidcEnabled = {
                    flagEvaluator.evaluateBoolean(
                        key = BackendFeatureFlag.AUTH_RAUTHY_OIDC_ENABLED.propertyKey,
                        context = backendContext,
                        defaultValue = BackendFeatureFlag.AUTH_RAUTHY_OIDC_ENABLED.defaultEnabled,
                    )
                },
                pkceProvider = get(),
            )
        }
    }
