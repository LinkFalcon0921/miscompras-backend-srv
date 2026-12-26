package com.miscompras.backend.di

import com.miscompras.backend.contracts.config.AppConfig
import com.miscompras.backend.contracts.config.DatabaseEngineConfig
import com.miscompras.backend.contracts.persistence.DatabaseLifecycle
import com.miscompras.backend.contracts.persistence.DatabaseProvider
import com.miscompras.backend.contracts.persistence.MigrationRunner
import com.miscompras.backend.contracts.persistence.TransactionRunner
import com.miscompras.backend.infrastructure.db.DefaultDatabaseFactory
import com.miscompras.backend.infrastructure.db.DefaultFlywayMigrationRunner
import com.miscompras.backend.infrastructure.db.DefaultTursoDatabaseProvider
import org.koin.dsl.binds
import org.koin.dsl.module
import javax.sql.DataSource

val databaseModule =
    module {
        single<DatabaseProvider> {
            val migrationRunnerFactory: (DataSource) -> MigrationRunner = { ds ->
                DefaultFlywayMigrationRunner(ds)
            }
            when (val db = get<AppConfig>().database) {
                is DatabaseEngineConfig.Postgres ->
                    DefaultDatabaseFactory(
                        config = db,
                        migrationRunnerFactory = migrationRunnerFactory,
                    )

                is DatabaseEngineConfig.Turso ->
                    DefaultTursoDatabaseProvider(
                        config = db,
                        migrationRunnerFactory = migrationRunnerFactory,
                    )
            }
        } binds arrayOf(DatabaseLifecycle::class, TransactionRunner::class)
    }
