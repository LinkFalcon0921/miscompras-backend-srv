package com.miscompras.backend.contracts.persistence

import com.miscompras.backend.contracts.config.DatabaseEngine
import com.miscompras.backend.contracts.health.HealthCheckable

/**
 * Summary returned after schema initialization / migration execution.
 */
data class MigrationReport(
    val engine: String,
    val migrationsApplied: Int,
    val currentSchemaVersion: String? = null,
)

/**
 * Port for database lifecycle, schema initialization/migrations, readiness, and orderly shutdown.
 * Intentionally exposes zero driver, ORM, or SQL-client types (compatible with Turso/SQLite and PostgreSQL).
 */
interface DatabaseLifecycle :
    AutoCloseable,
    HealthCheckable {
    fun init(): MigrationReport

    fun isInitialized(): Boolean
}

/**
 * Dual-engine database provider port extending [DatabaseLifecycle] with explicit [DatabaseEngine]
 * identification (Turso/libSQL vs PostgreSQL) per ADR-001.
 */
interface DatabaseProvider : DatabaseLifecycle {
    val engine: DatabaseEngine
}

/**
 * Segregated port responsible for executing engine-specific schema migrations
 * (`classpath:db/migration/sqlite` vs `classpath:db/migration/postgresql`).
 */
interface MigrationRunner {
    fun migrate(engine: DatabaseEngine): MigrationReport
}

/**
 * Routing hint for read/write splitting and replica-aware persistence implementations.
 */
sealed interface TransactionMode {
    /** Targets the primary writable node. */
    data object ReadWrite : TransactionMode

    /** Targets a read replica when available, falling back to primary if none is configured. */
    data class ReadOnlyReplica(
        val allowStaleReads: Boolean = true,
    ) : TransactionMode
}

/**
 * Engine-agnostic transaction isolation levels.
 * Adapters map these to the closest supported isolation semantics of Turso/SQLite or PostgreSQL.
 */
enum class TransactionIsolation {
    DEFAULT,
    READ_COMMITTED,
    REPEATABLE_READ,
    SERIALIZABLE,
}

/**
 * Marker scope passed to transactional blocks executed by [TransactionRunner].
 */
interface TransactionScope {
    val mode: TransactionMode
    val isolation: TransactionIsolation
}

/**
 * Unit-of-Work port decoupling application use cases from Exposed, JDBC, libSQL, or Turso SDKs.
 */
interface TransactionRunner {
    suspend fun <T> execute(
        mode: TransactionMode = TransactionMode.ReadWrite,
        isolation: TransactionIsolation = TransactionIsolation.DEFAULT,
        block: suspend TransactionScope.() -> T,
    ): T
}
