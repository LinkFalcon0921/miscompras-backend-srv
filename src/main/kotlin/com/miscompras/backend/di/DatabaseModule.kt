package com.miscompras.backend.di

import com.miscompras.backend.contracts.config.AppConfig
import com.miscompras.backend.contracts.persistence.DatabaseLifecycle
import com.miscompras.backend.contracts.persistence.DatabaseProvider
import com.miscompras.backend.contracts.persistence.DatabaseRuntimeFactory
import com.miscompras.backend.contracts.persistence.DatabaseRuntimeHandle
import com.miscompras.backend.contracts.persistence.TransactionRunner
import com.miscompras.backend.infrastructure.db.DefaultDatabaseRuntimeFactory
import com.miscompras.backend.infrastructure.db.DefaultFlywayMigrationRunner
import org.koin.dsl.binds
import org.koin.dsl.module

val databaseModule =
    module {
        single<DatabaseRuntimeFactory> {
            DefaultDatabaseRuntimeFactory { ds ->
                DefaultFlywayMigrationRunner(ds)
            }
        }
        single<DatabaseRuntimeHandle> {
            val appConfig = get<AppConfig>()
            get<DatabaseRuntimeFactory>().create(
                config = appConfig.database,
                accessMode = appConfig.dbAccessMode,
            )
        }
        single<DatabaseProvider> {
            get<DatabaseRuntimeHandle>().provider
        } binds arrayOf(DatabaseLifecycle::class, TransactionRunner::class)
    }
