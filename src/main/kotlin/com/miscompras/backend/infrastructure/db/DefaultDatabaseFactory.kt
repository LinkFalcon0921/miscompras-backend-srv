package com.miscompras.backend.infrastructure.db

import com.miscompras.backend.config.DatabaseConfig
import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.flywaydb.core.Flyway
import org.jetbrains.exposed.sql.Database
import org.jetbrains.exposed.sql.transactions.TransactionManager
import org.jetbrains.exposed.sql.transactions.experimental.newSuspendedTransaction
import org.slf4j.LoggerFactory

class DefaultDatabaseFactory(
    private val config: DatabaseConfig,
) : DatabaseFactory {
    private val logger = LoggerFactory.getLogger(DefaultDatabaseFactory::class.java)
    private var dataSource: HikariDataSource? = null
    private var database: Database? = null

    override fun init(): Database {
        val existing = database
        if (existing != null) return existing

        val hikariConfig =
            HikariConfig().apply {
                jdbcUrl = config.url
                username = config.user
                password = config.password
                driverClassName = "org.postgresql.Driver"
                maximumPoolSize = config.maxPoolSize
                isAutoCommit = false
                transactionIsolation = "TRANSACTION_REPEATABLE_READ"
                poolName = "miscompras-hikari-pool"
                validate()
            }

        val ds = HikariDataSource(hikariConfig)
        dataSource = ds

        logger.info("Running Flyway database migrations...")
        val migrationResult =
            Flyway
                .configure()
                .dataSource(ds)
                .locations("classpath:db/migration")
                .baselineOnMigrate(true)
                .load()
                .migrate()
        logger.info("Flyway migrations completed. Applied: {}", migrationResult.migrationsExecuted)

        val db = Database.connect(ds)
        database = db
        return db
    }

    override suspend fun isHealthy(): Boolean {
        val db = database ?: return false
        return runCatching {
            withContext(Dispatchers.IO) {
                newSuspendedTransaction(db = db) {
                    exec("SELECT 1") { rs -> rs.next() && rs.getInt(1) == 1 } ?: false
                }
            }
        }.onFailure { ex ->
            logger.warn("PostgreSQL readiness check failed: {}", ex.message)
        }.getOrDefault(false)
    }

    override fun close() {
        database?.let { TransactionManager.closeAndUnregister(it) }
        database = null
        dataSource?.close()
        dataSource = null
    }
}
