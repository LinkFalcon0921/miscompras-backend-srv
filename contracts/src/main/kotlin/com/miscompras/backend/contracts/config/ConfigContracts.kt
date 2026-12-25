package com.miscompras.backend.contracts.config

import com.miscompras.backend.contracts.common.VersionInfo
import com.miscompras.core.contracts.ApiLimits
import com.miscompras.core.contracts.domain.EnvelopePolicyConfig

/**
 * Runtime deployment environment profile.
 */
enum class AppEnvironment(
    val value: String,
) {
    LOCAL("local"),
    DEV("dev"),
    QA("qa"),
    STAGING("staging"),
    PRODUCTION("production"),
    ;

    val isStructuredLogging: Boolean
        get() = this == QA || this == STAGING || this == PRODUCTION

    companion object {
        fun fromString(raw: String): AppEnvironment =
            entries.firstOrNull { it.value.equals(raw.trim(), ignoreCase = true) }
                ?: throw IllegalArgumentException(
                    "Invalid APP_ENV='$raw'. Expected one of: ${entries.joinToString { it.value }}",
                )
    }
}

/**
 * Supported relational database engines behind the dual-database strategy (ADR-001).
 */
enum class DatabaseEngine(
    val value: String,
    val migrationFolder: String,
) {
    /** Turso / libSQL / SQLite connected via Exposed JDBC (Dev / QA / Staging). */
    TURSO_LIBSQL("turso", "sqlite"),

    /** PostgreSQL via pgjdbc + HikariCP (Production). */
    POSTGRESQL("postgres", "postgresql"),
    ;

    companion object {
        fun fromString(raw: String): DatabaseEngine =
            entries.firstOrNull {
                it.value.equals(raw.trim(), ignoreCase = true) ||
                    it.name.equals(raw.trim(), ignoreCase = true)
            } ?: throw IllegalArgumentException(
                "Invalid DB_ENGINE='$raw'. Expected one of: ${entries.joinToString { it.value }}",
            )
    }
}

/**
 * Engine-agnostic database configuration supporting Turso (SQLite/libSQL) and PostgreSQL
 * with configurable pool, SQLite PRAGMA, and read-replica settings.
 */
sealed interface DatabaseEngineConfig {
    val engine: DatabaseEngine
    val engineName: String
        get() = engine.value
    val primaryUrl: String
    val maxPoolSize: Int
    val readReplicaUrls: List<String>

    data class Turso(
        override val primaryUrl: String,
        val authToken: String? = null,
        val embeddedReplicaPath: String? = null,
        val syncIntervalSeconds: Long? = null,
        override val maxPoolSize: Int = DEFAULT_TURSO_POOL_SIZE,
        val enableWal: Boolean = true,
        val enforceForeignKeys: Boolean = true,
        val busyTimeoutMs: Long = DEFAULT_BUSY_TIMEOUT_MS,
        override val readReplicaUrls: List<String> = emptyList(),
    ) : DatabaseEngineConfig {
        init {
            require(primaryUrl.isNotBlank()) { "Turso primaryUrl must not be blank." }
            require(maxPoolSize >= 1) { "Turso maxPoolSize must be >= 1, got $maxPoolSize." }
            require(busyTimeoutMs >= 0L) { "Turso busyTimeoutMs must be >= 0, got $busyTimeoutMs." }
            require(syncIntervalSeconds == null || syncIntervalSeconds > 0L) {
                "Turso syncIntervalSeconds must be > 0 when specified, got $syncIntervalSeconds."
            }
        }

        override val engine: DatabaseEngine = DatabaseEngine.TURSO_LIBSQL

        companion object {
            const val DEFAULT_TURSO_POOL_SIZE: Int = 1
            const val DEFAULT_BUSY_TIMEOUT_MS: Long = 5_000L
        }
    }

    data class Postgres(
        override val primaryUrl: String,
        val user: String,
        val password: String,
        override val maxPoolSize: Int = DEFAULT_POSTGRES_POOL_SIZE,
        override val readReplicaUrls: List<String> = emptyList(),
    ) : DatabaseEngineConfig {
        init {
            require(primaryUrl.isNotBlank()) { "Postgres primaryUrl must not be blank." }
            require(user.isNotBlank()) { "Postgres user must not be blank." }
            require(maxPoolSize >= 1) { "Postgres maxPoolSize must be >= 1, got $maxPoolSize." }
        }

        override val engine: DatabaseEngine = DatabaseEngine.POSTGRESQL

        companion object {
            const val DEFAULT_POSTGRES_POOL_SIZE: Int = 10
        }
    }
}

/**
 * Engine-agnostic cache configuration supporting distributed Redis or local in-memory mode.
 */
sealed interface CacheEngineConfig {
    val engineName: String

    data class Redis(
        val url: String,
    ) : CacheEngineConfig {
        init {
            require(url.isNotBlank()) { "Redis url must not be blank." }
        }

        override val engineName: String = "redis"
    }

    data class InMemory(
        val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    ) : CacheEngineConfig {
        init {
            require(maxEntries > 0) { "InMemory maxEntries must be > 0, got $maxEntries." }
        }

        override val engineName: String = "in-memory"

        companion object {
            const val DEFAULT_MAX_ENTRIES: Int = 10_000
        }
    }
}

/**
 * HTTP server binding and logging configuration.
 */
data class ServerConfig(
    val host: String = "0.0.0.0",
    val port: Int = 8080,
    val logLevel: String = "INFO",
) {
    init {
        require(host.isNotBlank()) { "ServerConfig.host must not be blank." }
        require(port in 1..65535) { "ServerConfig.port must be in 1..65535, got $port." }
        require(logLevel.isNotBlank()) { "ServerConfig.logLevel must not be blank." }
    }
}

/**
 * Constructor-injectable pagination and offline reconciliation batch limits.
 *
 * Loaded via `.properties` (`pagination.*`) -> `.env`/OS env (`PAGINATION_*`) -> [ApiLimits] defaults.
 */
data class PaginationLimitsConfig(
    val defaultPageSize: Int = ApiLimits.DEFAULT_TIMELINE_PAGE_SIZE,
    val maxPageSize: Int = ApiLimits.MAX_TIMELINE_PAGE_SIZE,
    val maxOfflineMutationsBatch: Int = ApiLimits.MAX_OFFLINE_MUTATIONS_BATCH,
) {
    init {
        require(defaultPageSize > 0) { "defaultPageSize must be > 0, got $defaultPageSize." }
        require(maxPageSize >= defaultPageSize) {
            "maxPageSize ($maxPageSize) must be >= defaultPageSize ($defaultPageSize)."
        }
        require(maxOfflineMutationsBatch > 0) {
            "maxOfflineMutationsBatch must be > 0, got $maxOfflineMutationsBatch."
        }
    }
}

data class JwtConfig(
    val secret: String,
    val issuer: String,
    val audience: String,
    val realm: String = "miscompras-api",
    val expirationSeconds: Long = 3600L,
)

data class CorsConfig(
    val allowedOrigins: List<String>,
)

data class RateLimitConfig(
    val defaultRequestsPerMinute: Int,
    val authRequestsPerMinute: Int = 20,
    val mutationsRequestsPerMinute: Int = 60,
)

/**
 * Immutable root configuration aggregate validated fail-fast before server startup.
 */
data class AppConfig(
    val environment: AppEnvironment,
    val port: Int,
    val logLevel: String,
    val database: DatabaseEngineConfig,
    val cache: CacheEngineConfig,
    val jwt: JwtConfig,
    val cors: CorsConfig,
    val rateLimit: RateLimitConfig,
    val server: ServerConfig = ServerConfig(port = port, logLevel = logLevel),
    val envelopePolicy: EnvelopePolicyConfig = EnvelopePolicyConfig(),
    val pagination: PaginationLimitsConfig = PaginationLimitsConfig(),
    val featureFlags: Map<String, Boolean> = emptyMap(),
    val versionInfo: VersionInfo =
        VersionInfo(
            serviceVersion = "0.2.2",
            coreVersion = "0.2.2",
            environment = environment,
        ),
)

/**
 * Fail-fast validation exception thrown before server startup when required runtime
 * configuration is missing or malformed. Never include secret values in [errors].
 */
class ConfigValidationException(
    val errors: List<String>,
) : IllegalStateException(
        "Application configuration failed fail-fast validation:\n" +
            errors.joinToString(separator = "\n") { " - $it" },
    )

/**
 * Fail-fast configuration loader port.
 */
interface EnvConfigLoader {
    fun load(): AppConfig
}
