package com.miscompras.backend.di

import com.miscompras.backend.contracts.config.AppConfig
import com.miscompras.backend.contracts.config.DatabaseEngineConfig
import com.miscompras.backend.contracts.persistence.DatabaseLifecycle
import com.miscompras.backend.contracts.persistence.DatabaseProvider
import com.miscompras.backend.contracts.persistence.TransactionRunner
import com.miscompras.backend.infrastructure.db.DefaultDatabaseFactory
import com.miscompras.backend.infrastructure.db.DefaultTursoDatabaseProvider
import org.koin.dsl.binds
import org.koin.dsl.module

val databaseModule =
    module {
        single<DatabaseProvider> {
            when (val db = get<AppConfig>().database) {
                is DatabaseEngineConfig.Postgres -> DefaultDatabaseFactory(db)
                is DatabaseEngineConfig.Turso -> DefaultTursoDatabaseProvider(db)
            }
        } binds arrayOf(DatabaseLifecycle::class, TransactionRunner::class)
    }
