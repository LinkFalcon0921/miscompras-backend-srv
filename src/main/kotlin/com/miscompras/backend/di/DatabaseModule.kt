package com.miscompras.backend.di

import com.miscompras.backend.config.AppConfig
import com.miscompras.backend.infrastructure.db.DatabaseFactory
import com.miscompras.backend.infrastructure.db.DefaultDatabaseFactory
import org.koin.dsl.module

val databaseModule =
    module {
        single<DatabaseFactory> { DefaultDatabaseFactory(get<AppConfig>().database) }
    }
