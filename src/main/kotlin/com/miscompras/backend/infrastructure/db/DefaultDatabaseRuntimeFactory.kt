package com.miscompras.backend.infrastructure.db

import com.miscompras.backend.contracts.config.ConfigValidationException
import com.miscompras.backend.contracts.config.DatabaseEngineConfig
import com.miscompras.backend.contracts.persistence.DatabaseProvider
import com.miscompras.backend.contracts.persistence.DatabaseRuntimeFactory
import com.miscompras.backend.contracts.persistence.DatabaseRuntimeHandle
import com.miscompras.backend.contracts.persistence.DbAccessMode
import com.miscompras.backend.contracts.persistence.MigrationRunner
import javax.sql.DataSource

/**
 * Default Factory/Builder for [DatabaseRuntimeHandle] supporting [DbAccessMode.JDBC]
 * and failing fast with [ConfigValidationException] if [DbAccessMode.R2DBC] is requested
 * before an R2DBC driver is enabled.
 */
class DefaultDatabaseRuntimeFactory(
    private val migrationRunnerFactory: (DataSource) -> MigrationRunner = { ds ->
        DefaultFlywayMigrationRunner(ds)
    },
) : DatabaseRuntimeFactory {
    override fun create(
        config: DatabaseEngineConfig,
        accessMode: DbAccessMode,
    ): DatabaseRuntimeHandle =
        when (accessMode) {
            DbAccessMode.JDBC -> {
                val provider =
                    when (config) {
                        is DatabaseEngineConfig.Postgres ->
                            DefaultDatabaseFactory(
                                config = config,
                                migrationRunnerFactory = migrationRunnerFactory,
                            )

                        is DatabaseEngineConfig.Turso ->
                            DefaultTursoDatabaseProvider(
                                config = config,
                                migrationRunnerFactory = migrationRunnerFactory,
                            )
                    }
                JdbcDatabaseRuntimeHandle(provider = provider)
            }

            DbAccessMode.R2DBC ->
                throw ConfigValidationException(
                    listOf(
                        "DB_ACCESS_MODE='r2dbc' is reserved for future non-blocking driver support " +
                            "and is not enabled yet. Active modes: ${DbAccessMode.JDBC.value}.",
                    ),
                )
        }
}

private class JdbcDatabaseRuntimeHandle(
    override val provider: DatabaseProvider,
) : DatabaseRuntimeHandle {
    override val accessMode: DbAccessMode = DbAccessMode.JDBC

    override fun close() {
        provider.close()
    }
}
