package com.miscompras.backend.infrastructure.db

import com.miscompras.backend.contracts.config.DatabaseEngine
import com.miscompras.backend.contracts.config.DatabaseEngineConfig
import com.miscompras.backend.contracts.health.ComponentHealth
import com.miscompras.backend.contracts.health.HealthStatus
import com.miscompras.backend.contracts.persistence.DatabaseProvider
import com.miscompras.backend.contracts.persistence.MigrationReport
import com.miscompras.backend.contracts.persistence.MigrationRunner
import com.miscompras.backend.contracts.persistence.TransactionIsolation
import com.miscompras.backend.contracts.persistence.TransactionMode
import com.miscompras.backend.contracts.persistence.TransactionRunner
import com.miscompras.backend.contracts.persistence.TransactionScope
import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.slf4j.MDCContext
import kotlinx.coroutines.withContext
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.slf4j.LoggerFactory
import java.sql.Connection
import javax.sql.DataSource
import kotlin.coroutines.coroutineContext
import kotlin.time.measureTimedValue

@OptIn(ExperimentalCoroutinesApi::class)
class DefaultDatabaseFactory(
    private val config: DatabaseEngineConfig.Postgres,
    private val migrationRunnerFactory: (DataSource) -> MigrationRunner,
    private val dbDispatcher: CoroutineDispatcher =
        Dispatchers.IO.limitedParallelism(config.maxPoolSize.coerceAtLeast(1)),
) : DatabaseProvider,
    TransactionRunner {
    private val logger = LoggerFactory.getLogger(DefaultDatabaseFactory::class.java)

    @Volatile
    private var dataSource: HikariDataSource? = null

    @Volatile
    private var database: Database? = null

    @Volatile
    private var lastReport: MigrationReport? = null

    override val engine: DatabaseEngine = config.engine
    override val componentName: String = config.engineName

    @Synchronized
    override fun init(): MigrationReport {
        lastReport?.let { return it }

        val hikariConfig =
            HikariConfig().apply {
                jdbcUrl = config.primaryUrl
                username = config.user
                password = config.password
                driverClassName = "org.postgresql.Driver"
                maximumPoolSize = config.maxPoolSize
                isAutoCommit = false
                transactionIsolation = "TRANSACTION_READ_COMMITTED"
                poolName = "miscompras-hikari-pool"
                validate()
            }

        val ds = HikariDataSource(hikariConfig)
        dataSource = ds

        val effectiveFlywayUrl = config.effectiveFlywayUrl
        val report =
            if (effectiveFlywayUrl == config.primaryUrl) {
                migrationRunnerFactory(ds).migrate(engine)
            } else {
                logger.info(
                    "Running Flyway migrations using dedicated FLYWAY_DATABASE_URL (separate from primary DATABASE_URL).",
                )
                val flywayConfig =
                    HikariConfig().apply {
                        jdbcUrl = effectiveFlywayUrl
                        username = config.user
                        password = config.password
                        driverClassName = "org.postgresql.Driver"
                        // Flyway on PostgreSQL requires >= 2 connections (pg_advisory_lock + migration execution).
                        maximumPoolSize = 2
                        minimumIdle = 1
                        isAutoCommit = true
                        poolName = "miscompras-flyway-pool"
                        validate()
                    }
                val flywayDs = HikariDataSource(flywayConfig)
                try {
                    migrationRunnerFactory(flywayDs).migrate(engine)
                } finally {
                    flywayDs.close()
                }
            }

        database = Database.connect(ds)
        lastReport = report
        return report
    }

    override fun isInitialized(): Boolean = database != null

    override suspend fun checkHealth(): ComponentHealth {
        val db =
            database ?: return ComponentHealth(
                component = componentName,
                status = HealthStatus.Unhealthy("Database has not been initialized."),
            )

        val (ok, elapsed) =
            measureTimedValue {
                try {
                    withContext(dbDispatcher + MDCContext()) {
                        transaction(db = db) {
                            exec("SELECT 1") { rs -> rs.next() && rs.getInt(1) == 1 } ?: false
                        }
                    }
                } catch (ex: CancellationException) {
                    throw ex
                } catch (ex: Exception) {
                    logger.warn("PostgreSQL readiness check failed: {}", ex.message)
                    false
                }
            }

        val status =
            if (ok) {
                HealthStatus.Healthy
            } else {
                HealthStatus.Unhealthy("Database connectivity check failed.")
            }
        return ComponentHealth(
            component = componentName,
            status = status,
            latencyMs = elapsed.inWholeMilliseconds,
        )
    }

    override suspend fun <T> execute(
        mode: TransactionMode,
        isolation: TransactionIsolation,
        block: TransactionScope.() -> T,
    ): T {
        val db = checkNotNull(database) { "Database must be initialized before executing transactions." }
        val jdbcIsolation =
            when (isolation) {
                TransactionIsolation.DEFAULT -> TransactionManager.managerFor(db).defaultIsolationLevel
                TransactionIsolation.READ_COMMITTED -> Connection.TRANSACTION_READ_COMMITTED
                TransactionIsolation.REPEATABLE_READ -> Connection.TRANSACTION_REPEATABLE_READ
                TransactionIsolation.SERIALIZABLE -> Connection.TRANSACTION_SERIALIZABLE
            }
        val readOnly = mode is TransactionMode.ReadOnlyReplica
        val scope =
            object : TransactionScope {
                override val mode: TransactionMode = mode
                override val isolation: TransactionIsolation = isolation
            }

        return withContext(dbDispatcher + MDCContext()) {
            coroutineContext.ensureActive()
            transaction(
                db = db,
                transactionIsolation = jdbcIsolation,
                readOnly = readOnly,
            ) {
                scope.block()
            }
        }
    }

    @Synchronized
    override fun close() {
        database?.let { TransactionManager.closeAndUnregister(it) }
        database = null
        lastReport = null
        dataSource?.close()
        dataSource = null
    }
}
