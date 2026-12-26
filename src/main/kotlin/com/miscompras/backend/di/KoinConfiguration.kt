package com.miscompras.backend.di

import com.miscompras.backend.contracts.config.AppConfig
import io.ktor.server.application.Application
import io.ktor.server.application.install
import org.koin.core.module.Module
import org.koin.ktor.plugin.Koin
import org.koin.logger.slf4jLogger

fun allAppModules(appConfig: AppConfig? = null): List<Module> =
    listOf(
        configModule(appConfig),
        sharedCoreModule,
        databaseModule,
        repositoryModule,
        domainModule,
        redisModule,
        securityModule,
        errorHandlingModule,
    )

fun Application.configureKoin(
    appConfig: AppConfig? = null,
    overrideModules: List<Module> = emptyList(),
) {
    install(Koin) {
        slf4jLogger()
        modules(allAppModules(appConfig) + overrideModules)
    }
}
