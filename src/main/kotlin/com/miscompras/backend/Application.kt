package com.miscompras.backend

import com.miscompras.backend.config.DefaultEnvConfigLoader
import com.miscompras.backend.contracts.auth.AnonymousSessionCleanupJob
import com.miscompras.backend.contracts.auth.AnonymousSessionService
import com.miscompras.backend.contracts.auth.OidcAuthClient
import com.miscompras.backend.contracts.auth.RauthyOidcAuthService
import com.miscompras.backend.contracts.cache.CacheStore
import com.miscompras.backend.contracts.common.ClockProvider
import com.miscompras.backend.contracts.config.AppConfig
import com.miscompras.backend.contracts.config.BackendFeatureFlag
import com.miscompras.backend.contracts.config.FlagResilienceCache
import com.miscompras.backend.contracts.domain.CardService
import com.miscompras.backend.contracts.domain.IdempotencyCoordinator
import com.miscompras.backend.contracts.domain.InviteService
import com.miscompras.backend.contracts.domain.MemberService
import com.miscompras.backend.contracts.domain.RoomService
import com.miscompras.backend.contracts.domain.RoomSnapshotService
import com.miscompras.backend.contracts.domain.SettlementService
import com.miscompras.backend.contracts.domain.TimelineService
import com.miscompras.backend.contracts.health.HealthCheckPort
import com.miscompras.backend.contracts.persistence.DatabaseLifecycle
import com.miscompras.backend.contracts.realtime.RoomEventBroadcaster
import com.miscompras.backend.contracts.realtime.RoomRealtimeService
import com.miscompras.backend.contracts.security.AuthProviderManager
import com.miscompras.backend.contracts.security.DistributedRateLimitStore
import com.miscompras.backend.di.configureKoin
import com.miscompras.backend.errors.ErrorHandlingContext
import com.miscompras.backend.errors.ErrorHandlingOutcome
import com.miscompras.backend.flags.FlagQualifiers
import com.miscompras.backend.flags.security.BackendBootstrapSecretVerifier
import com.miscompras.backend.flags.toFlagEnvironment
import com.miscompras.backend.flags.unleash.UnleashSdkClient
import com.miscompras.backend.infrastructure.redis.ValkeyClientProvider
import com.miscompras.backend.infrastructure.security.JwtVerifierProvider
import com.miscompras.backend.plugins.configureHttpSecurity
import com.miscompras.backend.plugins.configureLogging
import com.miscompras.backend.plugins.configureRateLimiting
import com.miscompras.backend.plugins.configureSecurity
import com.miscompras.backend.plugins.configureSerialization
import com.miscompras.backend.plugins.configureSse
import com.miscompras.backend.plugins.configureStatusPages
import com.miscompras.backend.routes.DEFAULT_BODY_JSON_OVERHEAD_BYTES
import com.miscompras.backend.routes.anonymousAuthRoutes
import com.miscompras.backend.routes.bootstrapRoutes
import com.miscompras.backend.routes.cardRoutes
import com.miscompras.backend.routes.healthRoutes
import com.miscompras.backend.routes.inviteRoutes
import com.miscompras.backend.routes.memberRoutes
import com.miscompras.backend.routes.rauthyAuthRoutes
import com.miscompras.backend.routes.roomRoutes
import com.miscompras.backend.routes.roomSnapshotRoutes
import com.miscompras.backend.routes.roomSseRoutes
import com.miscompras.backend.routes.settlementRoutes
import com.miscompras.backend.routes.systemRoutes
import com.miscompras.backend.routes.timelineRoutes
import com.miscompras.core.contracts.ErrorHandlerChainLink
import com.miscompras.core.contracts.flags.FeatureFlagEvaluator
import com.miscompras.core.contracts.flags.FlagEnvironmentKeyMapper
import com.miscompras.core.models.FlagEvaluationContext
import com.miscompras.core.models.FlagPlatform
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationStopped
import io.ktor.server.application.ApplicationStopping
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.routing.routing
import org.koin.core.module.Module
import org.koin.core.qualifier.named
import org.koin.ktor.ext.inject
import org.slf4j.LoggerFactory

fun main() {
    val config =
        DefaultEnvConfigLoader(
            com.miscompras.backend.config
                .DefaultHierarchicalConfigSource(),
        ).load()
    embeddedServer(
        factory = CIO,
        port = config.port,
        host = config.server.host,
        module = { module(appConfig = config) },
    ).start(wait = true)
}

fun Application.module(
    appConfig: AppConfig? = null,
    overrideModules: List<Module> = emptyList(),
    initializeInfrastructure: Boolean = true,
) {
    val logger = LoggerFactory.getLogger("Application")
    configureKoin(appConfig = appConfig, overrideModules = overrideModules)

    val config: AppConfig by inject()
    val featureFlagEvaluator: FeatureFlagEvaluator by inject()
    val environmentKeyMapper: FlagEnvironmentKeyMapper by inject()
    val backendSecretVerifier: BackendBootstrapSecretVerifier by inject()
    val databaseLifecycle: DatabaseLifecycle by inject()
    val healthCheckPort: HealthCheckPort by inject()
    val cacheStore: CacheStore by inject()
    val roomEventBroadcaster: RoomEventBroadcaster by inject()
    val roomRealtimeService: RoomRealtimeService by inject()
    val roomService: RoomService by inject()
    val roomSnapshotService: RoomSnapshotService by inject()
    val anonymousSessionService: AnonymousSessionService by inject()
    val anonymousSessionCleanupJob: AnonymousSessionCleanupJob by inject()
    val oidcAuthClient: OidcAuthClient by inject()
    val rauthyOidcAuthService: RauthyOidcAuthService by inject()
    val memberService: MemberService by inject()
    val inviteService: InviteService by inject()
    val cardService: CardService by inject()
    val timelineService: TimelineService by inject()
    val settlementService: SettlementService by inject()
    val idempotencyCoordinator: IdempotencyCoordinator by inject()
    val distributedRateLimitStore: DistributedRateLimitStore by inject()
    val jwtVerifierProvider: JwtVerifierProvider by inject()
    val authProviderManager: AuthProviderManager by inject()
    val clockProvider: ClockProvider by inject()
    val errorHandlerChain: ErrorHandlerChainLink<ErrorHandlingContext, ErrorHandlingOutcome> by inject()

    val valkeyClientProvider: ValkeyClientProvider? =
        if (config.redis.enabled) {
            inject<ValkeyClientProvider>().value
        } else {
            null
        }
    val clientUnleashSdkClient: UnleashSdkClient? =
        if (config.featureFlagRuntime.isClientUnleashActive) {
            inject<UnleashSdkClient>(named(FlagQualifiers.CLIENT_UNLEASH_SDK_CLIENT)).value
        } else {
            null
        }
    val serverUnleashSdkClient: UnleashSdkClient? =
        if (config.featureFlagRuntime.isServerUnleashActive) {
            inject<UnleashSdkClient>(named(FlagQualifiers.SERVER_UNLEASH_SDK_CLIENT)).value
        } else {
            null
        }
    val flagResilienceCache: FlagResilienceCache by inject()

    // Subscribe lifecycle shutdown hooks BEFORE initializing infrastructure or starting
    // background threads (Unleash polling / flag cache warm-up) so failed startups never leak resources.
    val closeablesOnStopped: List<Pair<String, AutoCloseable>> =
        buildList {
            add("roomEventBroadcaster" to roomEventBroadcaster)
            add("oidcAuthClient" to oidcAuthClient)
            add("cacheStore" to cacheStore)
            add("distributedRateLimitStore" to distributedRateLimitStore)
            add("databaseLifecycle" to databaseLifecycle)
            add("flagResilienceCache" to flagResilienceCache)
            if (valkeyClientProvider != null) {
                add("valkeyClientProvider" to valkeyClientProvider)
            }
        }

    monitor.subscribe(ApplicationStopping) {
        try {
            anonymousSessionCleanupJob.close()
        } catch (ex: Exception) {
            logger.debug("Error stopping anonymous session cleanup job: {}", ex.message)
        }
        try {
            roomRealtimeService.close()
        } catch (ex: Exception) {
            logger.debug("Error draining active SSE streams: {}", ex.message)
        }
        clientUnleashSdkClient?.let {
            try {
                it.shutdown()
            } catch (ex: Exception) {
                logger.debug("Error shutting down client UnleashSdkClient: {}", ex.message)
            }
        }
        serverUnleashSdkClient?.let {
            try {
                it.shutdown()
            } catch (ex: Exception) {
                logger.debug("Error shutting down server UnleashSdkClient: {}", ex.message)
            }
        }
    }

    monitor.subscribe(ApplicationStopped) {
        closeablesOnStopped.forEach { (name, closeable) ->
            try {
                closeable.close()
            } catch (ex: Exception) {
                logger.debug("Error closing {}: {}", name, ex.message)
            }
        }
    }

    if (initializeInfrastructure) {
        val migrationReport = databaseLifecycle.init()
        logger.info(
            "Database initialized [engine={}, migrationsApplied={}, schemaVersion={}]",
            migrationReport.engine,
            migrationReport.migrationsApplied,
            migrationReport.currentSchemaVersion,
        )
        anonymousSessionCleanupJob.start()
    }

    val activeFlagEnvironment = environmentKeyMapper.toFlagEnvironment(config.environment)
    val backendFlagContext =
        FlagEvaluationContext(
            platform = FlagPlatform.BACKEND,
            environment = activeFlagEnvironment,
        )
    val mobileFlagContext =
        FlagEvaluationContext(
            platform = FlagPlatform.MOBILE,
            environment = activeFlagEnvironment,
        )

    clientUnleashSdkClient?.start()
    serverUnleashSdkClient?.start()

    configureLogging()
    configureHttpSecurity(
        environment = config.environment,
        corsConfig = config.cors,
        trustForwardedHeaders = config.security.trustForwardedHeaders,
    )
    configureSerialization()
    configureStatusPages(errorHandlerChain)
    configureRateLimiting(
        rateLimitConfig = config.rateLimit,
        rateLimitStore = distributedRateLimitStore,
        isEnabled = {
            featureFlagEvaluator.evaluateBoolean(
                key = BackendFeatureFlag.RATE_LIMIT_ENABLED.propertyKey,
                context = backendFlagContext,
                defaultValue = BackendFeatureFlag.RATE_LIMIT_ENABLED.defaultEnabled,
            )
        },
    )
    configureSecurity(
        jwtVerifierProvider = jwtVerifierProvider,
        authProviderManager = authProviderManager,
        clockProvider = clockProvider,
    )
    configureSse()

    val maxBodyBytes = config.envelopePolicy.maxPayloadBytes + DEFAULT_BODY_JSON_OVERHEAD_BYTES

    routing {
        healthRoutes(
            healthCheckPort = healthCheckPort,
            redisEnabled = config.redis.enabled,
        )
        bootstrapRoutes(
            appConfig = config,
            featureFlagEvaluator = featureFlagEvaluator,
            environmentKeyMapper = environmentKeyMapper,
            backendSecretVerifier = backendSecretVerifier,
        )
        anonymousAuthRoutes(anonymousSessionService = anonymousSessionService)
        rauthyAuthRoutes(rauthyOidcAuthService = rauthyOidcAuthService)
        roomRoutes(
            roomService = roomService,
            idempotencyCoordinator = idempotencyCoordinator,
            maxBodyBytes = maxBodyBytes,
        )
        roomSnapshotRoutes(roomSnapshotService = roomSnapshotService)
        memberRoutes(
            memberService = memberService,
            idempotencyCoordinator = idempotencyCoordinator,
            maxBodyBytes = maxBodyBytes,
        )
        inviteRoutes(
            inviteService = inviteService,
            idempotencyCoordinator = idempotencyCoordinator,
            maxBodyBytes = maxBodyBytes,
        )
        cardRoutes(
            cardService = cardService,
            idempotencyCoordinator = idempotencyCoordinator,
            maxBodyBytes = maxBodyBytes,
        )
        timelineRoutes(
            timelineService = timelineService,
            paginationLimits = config.pagination,
        )
        settlementRoutes(
            settlementService = settlementService,
            idempotencyCoordinator = idempotencyCoordinator,
            maxBodyBytes = maxBodyBytes,
        )
        roomSseRoutes(
            roomRealtimeService = roomRealtimeService,
            isRealtimeEnabled = {
                featureFlagEvaluator.evaluateBoolean(
                    key = BackendFeatureFlag.SSE_REALTIME_ENABLED.propertyKey,
                    context = backendFlagContext,
                    defaultValue = BackendFeatureFlag.SSE_REALTIME_ENABLED.defaultEnabled,
                )
            },
        )
        systemRoutes()
    }
}
