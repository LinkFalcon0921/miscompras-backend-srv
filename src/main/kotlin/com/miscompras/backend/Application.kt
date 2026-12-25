package com.miscompras.backend

import com.miscompras.backend.config.DefaultEnvConfigLoader
import com.miscompras.backend.contracts.cache.CacheStore
import com.miscompras.backend.contracts.config.AppConfig
import com.miscompras.backend.contracts.config.BackendFeatureFlag
import com.miscompras.backend.contracts.config.FeatureFlagProvider
import com.miscompras.backend.contracts.persistence.DatabaseLifecycle
import com.miscompras.backend.contracts.realtime.RoomEventBroadcaster
import com.miscompras.backend.di.configureKoin
import com.miscompras.backend.infrastructure.security.JwtVerifierProvider
import com.miscompras.backend.plugins.configureHttpSecurity
import com.miscompras.backend.plugins.configureLogging
import com.miscompras.backend.plugins.configureRateLimiting
import com.miscompras.backend.plugins.configureSecurity
import com.miscompras.backend.plugins.configureSerialization
import com.miscompras.backend.plugins.configureSse
import com.miscompras.backend.plugins.configureStatusPages
import com.miscompras.backend.routes.bootstrapRoutes
import com.miscompras.backend.routes.healthRoutes
import com.miscompras.backend.routes.systemRoutes
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationStopping
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.routing.routing
import io.lettuce.core.RedisClient
import org.koin.core.module.Module
import org.koin.ktor.ext.inject
import org.slf4j.LoggerFactory

fun main() {
    val config = DefaultEnvConfigLoader().load()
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
    val featureFlagProvider: FeatureFlagProvider by inject()
    val databaseLifecycle: DatabaseLifecycle by inject()
    val cacheStore: CacheStore by inject()
    val roomEventBroadcaster: RoomEventBroadcaster by inject()
    val jwtVerifierProvider: JwtVerifierProvider by inject()

    if (initializeInfrastructure) {
        val migrationReport = databaseLifecycle.init()
        logger.info(
            "Database initialized [engine={}, migrationsApplied={}, schemaVersion={}]",
            migrationReport.engine,
            migrationReport.migrationsApplied,
            migrationReport.currentSchemaVersion,
        )
    }

    monitor.subscribe(ApplicationStopping) {
        try {
            roomEventBroadcaster.close()
        } catch (ex: Exception) {
            logger.debug("Error closing broadcaster: {}", ex.message)
        }
        try {
            cacheStore.close()
        } catch (ex: Exception) {
            logger.debug("Error closing cacheStore: {}", ex.message)
        }
        try {
            databaseLifecycle.close()
        } catch (ex: Exception) {
            logger.debug("Error closing databaseLifecycle: {}", ex.message)
        }
        if (featureFlagProvider.isEnabled(BackendFeatureFlag.CACHE_ENABLED)) {
            try {
                val redisClient: RedisClient by inject()
                redisClient.shutdown()
            } catch (ex: Exception) {
                logger.debug("Error shutting down RedisClient: {}", ex.message)
            }
        }
    }

    configureLogging()
    configureHttpSecurity(
        environment = config.environment,
        corsConfig = config.cors,
        trustForwardedHeaders = config.security.trustForwardedHeaders,
    )
    configureSerialization()
    configureStatusPages()
    configureRateLimiting(
        rateLimitConfig = config.rateLimit,
        enabled = featureFlagProvider.isEnabled(BackendFeatureFlag.RATE_LIMITING_ENABLED),
    )
    configureSecurity(jwtVerifierProvider)
    configureSse()

    routing {
        healthRoutes(
            databaseLifecycle = databaseLifecycle,
            cacheStore = cacheStore,
        )
        bootstrapRoutes(
            appConfig = config,
            featureFlagProvider = featureFlagProvider,
        )
        systemRoutes()
    }
}
