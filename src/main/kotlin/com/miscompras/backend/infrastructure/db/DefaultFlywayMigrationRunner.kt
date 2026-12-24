package com.miscompras.backend.infrastructure.db

import com.miscompras.backend.contracts.config.DatabaseEngine
import com.miscompras.backend.contracts.persistence.MigrationReport
import com.miscompras.backend.contracts.persistence.MigrationRunner
import org.flywaydb.core.Flyway
import org.slf4j.LoggerFactory
import javax.sql.DataSource

/**
 * Default Flyway-backed [MigrationRunner] selecting engine-specific migration scripts from
 * `classpath:db/migration/sqlite` or `classpath:db/migration/postgresql` per ADR-001.
 */
class DefaultFlywayMigrationRunner(
    private val dataSource: DataSource,
) : MigrationRunner {
    private val logger = LoggerFactory.getLogger(DefaultFlywayMigrationRunner::class.java)

    override fun migrate(engine: DatabaseEngine): MigrationReport {
        val location = "classpath:db/migration/${engine.migrationFolder}"
        logger.info("Running Flyway migrations [engine={}, location={}]...", engine.value, location)
        val result =
            Flyway
                .configure()
                .dataSource(dataSource)
                .locations(location)
                .baselineOnMigrate(true)
                .load()
                .migrate()
        logger.info(
            "Flyway migrations completed [engine={}, applied={}, targetVersion={}].",
            engine.value,
            result.migrationsExecuted,
            result.targetSchemaVersion,
        )
        return MigrationReport(
            engine = engine.value,
            migrationsApplied = result.migrationsExecuted,
            currentSchemaVersion = result.targetSchemaVersion,
        )
    }
}
