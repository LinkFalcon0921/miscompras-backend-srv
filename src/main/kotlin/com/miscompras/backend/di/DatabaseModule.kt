package com.miscompras.backend.di

import com.miscompras.backend.contracts.config.AppConfig
import com.miscompras.backend.contracts.config.DatabaseEngineConfig
import com.miscompras.backend.contracts.persistence.DatabaseLifecycle
import com.miscompras.backend.contracts.persistence.DatabaseProvider
import com.miscompras.backend.contracts.persistence.TransactionRunner
import com.miscompras.backend.infrastructure.db.DefaultDatabaseFactory
import org.koin.dsl.binds
import org.koin.dsl.module

val databaseModule =
    module {
        single {
            when (val db = get<AppConfig>().database) {
                is DatabaseEngineConfig.Postgres -> DefaultDatabaseFactory(db)
                is DatabaseEngineConfig.Turso ->
                    error("Turso database adapter will be registered in Phase 1.3. Configure DB_ENGINE=postgres for now.")
            }
        } binds arrayOf(DatabaseProvider::class, DatabaseLifecycle::class, TransactionRunner::class)
    }
