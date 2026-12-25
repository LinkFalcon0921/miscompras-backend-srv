package com.miscompras.backend.infrastructure.db

import com.miscompras.backend.contracts.config.DatabaseEngine
import com.miscompras.backend.contracts.config.DatabaseEngineConfig
import com.miscompras.backend.contracts.health.ComponentHealth
import com.miscompras.backend.contracts.health.HealthStatus
import com.miscompras.backend.contracts.persistence.DatabaseProvider
import com.miscompras.backend.contracts.persistence.MigrationReport
import com.miscompras.backend.contracts.persistence.TransactionIsolation
import com.miscompras.backend.contracts.persistence.TransactionMode
import com.miscompras.backend.contracts.persistence.TransactionRunner
import com.miscompras.backend.contracts.persistence.TransactionScope
import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.slf4j.LoggerFactory
import java.sql.Connection
import kotlin.time.measureTimedValue

/**
 * Dual-database [DatabaseProvider] and [TransactionRunner] implementation for Turso / SQLite
 * via Exposed 1.6.2 JDBC (`org.xerial:sqlite-jdbc`) + Flyway `db/migration/sqlite` (ADR-001).
 *
 * Applies configurable SQLite concurrency/integrity PRAGMAs (`WAL`, `foreign_keys`, `busy_timeout`)
 * and keeps pool concurrency bounded to prevent `SQLITE_BUSY` lock contention.
 */
class DefaultTursoDatabaseProvider(
    private val config: DatabaseEngineConfig.Turso,
) : DatabaseProvider,
    TransactionRunner {
    private val logger = LoggerFactory.getLogger(DefaultTursoDatabaseProvider::class.java)
    private var dataSource: HikariDataSource? = null
    private var database: Database? = null
    private var lastReport: MigrationReport? = null

    override val engine: DatabaseEngine = config.engine
    override val componentName: String = config.engineName

    override fun init(): MigrationReport {
        lastReport?.let { return it }

        val resolvedJdbcUrl = resolveJdbcUrl(config)

        val hikariConfig =
            HikariConfig().apply {
                jdbcUrl = resolvedJdbcUrl
                driverClassName = "org.sqlite.JDBC"
                maximumPoolSize = config.maxPoolSize
                isAutoCommit = false
                transactionIsolation = "TRANSACTION_SERIALIZABLE"
                poolName = "miscompras-turso-sqlite-pool"
                if (config.enableWal) addDataSourceProperty("journal_mode", "WAL")
                if (config.enforceForeignKeys) addDataSourceProperty("foreign_keys", "true")
                if (config.busyTimeoutMs >= 0L) addDataSourceProperty("busy_timeout", config.busyTimeoutMs.toString())
                validate()
            }

        val ds = HikariDataSource(hikariConfig)
        dataSource = ds

        val report = DefaultFlywayMigrationRunner(ds).migrate(engine)
        database = Database.connect(ds)
        lastReport = report
        return report
    }

    override fun isInitialized(): Boolean = database != null

    override suspend fun checkHealth(): ComponentHealth {
        val db =
            database ?: return ComponentHealth(
                component = componentName,
                status = HealthStatus.Unhealthy("Turso/SQLite database has not been initialized."),
            )

        val (ok, elapsed) =
            measureTimedValue {
                runCatching {
                    withContext(Dispatchers.IO) {
                        transaction(db = db) {
                            exec("SELECT 1") { rs -> rs.next() && rs.getInt(1) == 1 } ?: false
                        }
                    }
                }.onFailure { ex ->
                    logger.warn("Turso/SQLite readiness check failed: {}", ex.message)
                }.getOrDefault(false)
            }

        val status =
            if (ok) {
                HealthStatus.Healthy
            } else {
                HealthStatus.Unhealthy("Turso/SQLite connectivity check failed.")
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
        block: suspend TransactionScope.() -> T,
    ): T {
        val db = checkNotNull(database) { "Turso/SQLite database must be initialized before executing transactions." }
        // SQLite JDBC supports TRANSACTION_SERIALIZABLE and TRANSACTION_READ_UNCOMMITTED;
        // map higher/default isolation levels safely to TRANSACTION_SERIALIZABLE.
        val jdbcIsolation = Connection.TRANSACTION_SERIALIZABLE
        val scope =
            object : TransactionScope {
                override val mode: TransactionMode = mode
                override val isolation: TransactionIsolation = isolation
            }

        return withContext(Dispatchers.IO) {
            // SQLite JDBC throws SQLiteException if connection.isReadOnly is toggled on an established
            // connection; keep readOnly = false here while PostgreSQL retains readOnly = true.
            transaction(
                db = db,
                transactionIsolation = jdbcIsolation,
                readOnly = false,
            ) {
                runBlocking { scope.block() }
            }
        }
    }

    override fun close() {
        database?.let { TransactionManager.closeAndUnregister(it) }
        database = null
        lastReport = null
        dataSource?.close()
        dataSource = null
    }

    companion object {
        internal fun resolveJdbcUrl(config: DatabaseEngineConfig.Turso): String {
            val replicaPath = config.embeddedReplicaPath?.trim()?.takeIf { it.isNotEmpty() }
            if (replicaPath != null) {
                return if (replicaPath.startsWith("jdbc:sqlite:")) replicaPath else "jdbc:sqlite:$replicaPath"
            }
            val raw = config.primaryUrl.trim()
            return when {
                raw.startsWith("jdbc:sqlite:") -> raw
                raw.startsWith("file:") -> "jdbc:sqlite:${raw.removePrefix("file:")}"
                else -> raw
            }
        }

        internal fun buildPragmaInitSql(config: DatabaseEngineConfig.Turso): String =
            buildList {
                if (config.enableWal) add("PRAGMA journal_mode=WAL;")
                if (config.enforceForeignKeys) add("PRAGMA foreign_keys=ON;")
                if (config.busyTimeoutMs >= 0L) add("PRAGMA busy_timeout=${config.busyTimeoutMs};")
            }.joinToString(separator = " ")
    }
}
