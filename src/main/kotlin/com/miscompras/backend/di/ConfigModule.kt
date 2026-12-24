package com.miscompras.backend.di

import com.miscompras.backend.config.DefaultEnvConfigLoader
import com.miscompras.backend.contracts.config.AppConfig
import com.miscompras.backend.contracts.config.EnvConfigLoader
import org.koin.dsl.module

fun configModule(appConfig: AppConfig? = null) =
    module {
        single<EnvConfigLoader> { DefaultEnvConfigLoader() }
        single<AppConfig> { appConfig ?: get<EnvConfigLoader>().load() }
    }
