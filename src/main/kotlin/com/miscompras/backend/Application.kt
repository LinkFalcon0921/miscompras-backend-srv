package com.miscompras.backend

import com.miscompras.backend.config.AppConfig
import com.miscompras.backend.config.DefaultEnvConfigLoader
import com.miscompras.backend.di.configureKoin
import com.miscompras.backend.infrastructure.cache.CacheStore
import com.miscompras.backend.infrastructure.db.DatabaseFactory
import com.miscompras.backend.plugins.configureCors
import com.miscompras.backend.plugins.configureLogging
import com.miscompras.backend.plugins.configureRateLimiting
import com.miscompras.backend.plugins.configureSecurity
import com.miscompras.backend.plugins.configureSerialization
import com.miscompras.backend.plugins.configureSse
import com.miscompras.backend.plugins.configureStatusPages
import com.miscompras.backend.realtime.RoomEventBroadcaster
import com.miscompras.backend.routes.healthRoutes
import com.miscompras.backend.routes.systemRoutes
import com.miscompras.backend.security.TokenService
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationStopping
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.routing.routing
import io.lettuce.core.RedisClient
import org.koin.core.module.Module
import org.koin.ktor.ext.inject

fun main() {
    val config = DefaultEnvConfigLoader().load()
    embeddedServer(
        factory = CIO,
        port = config.port,
        host = "0.0.0.0",
        module = { module(appConfig = config) },
    ).start(wait = true)
}

fun Application.module(
    appConfig: AppConfig? = null,
    overrideModules: List<Module> = emptyList(),
    initializeInfrastructure: Boolean = true,
) {
    configureKoin(appConfig = appConfig, overrideModules = overrideModules)

    val config: AppConfig by inject()
    val databaseFactory: DatabaseFactory by inject()
    val cacheStore: CacheStore by inject()
    val roomEventBroadcaster: RoomEventBroadcaster by inject()
    val tokenService: TokenService by inject()

    if (initializeInfrastructure) {
        databaseFactory.init()
    }

    monitor.subscribe(ApplicationStopping) {
        runCatching { roomEventBroadcaster.close() }.getOrNull()
        runCatching { cacheStore.close() }.getOrNull()
        runCatching { databaseFactory.close() }.getOrNull()
        runCatching {
            val redisClient: RedisClient by inject()
            redisClient.shutdown()
        }.getOrNull()
    }

    configureLogging()
    configureSerialization()
    configureCors(config.cors)
    configureRateLimiting(config.rateLimit)
    configureStatusPages()
    configureSecurity(tokenService)
    configureSse()

    routing {
        healthRoutes(
            databaseFactory = databaseFactory,
            cacheStore = cacheStore,
        )
        systemRoutes()
    }
}
