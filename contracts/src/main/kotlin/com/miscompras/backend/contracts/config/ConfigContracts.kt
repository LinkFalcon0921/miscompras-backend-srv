package com.miscompras.backend.contracts.config

/**
 * Runtime deployment environment profile.
 */
enum class AppEnvironment(
    val value: String,
) {
    LOCAL("local"),
    STAGING("staging"),
    PRODUCTION("production"),
    ;

    val isStructuredLogging: Boolean
        get() = this == STAGING || this == PRODUCTION

    companion object {
        fun fromString(raw: String): AppEnvironment =
            entries.firstOrNull { it.value.equals(raw.trim(), ignoreCase = true) }
                ?: throw IllegalArgumentException(
                    "Invalid APP_ENV='$raw'. Expected one of: ${entries.joinToString { it.value }}",
                )
    }
}

/**
 * Engine-agnostic database configuration supporting Turso (SQLite/libSQL) and PostgreSQL
 * with optional read-replica endpoints for future read/write splitting and rotation.
 */
sealed interface DatabaseEngineConfig {
    val engineName: String
    val primaryUrl: String
    val readReplicaUrls: List<String>

    data class Turso(
        override val primaryUrl: String,
        val authToken: String? = null,
        val embeddedReplicaPath: String? = null,
        val syncIntervalSeconds: Long? = null,
        override val readReplicaUrls: List<String> = emptyList(),
    ) : DatabaseEngineConfig {
        override val engineName: String = "turso"
    }

    data class Postgres(
        override val primaryUrl: String,
        val user: String,
        val password: String,
        val maxPoolSize: Int = 10,
        override val readReplicaUrls: List<String> = emptyList(),
    ) : DatabaseEngineConfig {
        override val engineName: String = "postgres"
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
        override val engineName: String = "redis"
    }

    data class InMemory(
        val maxEntries: Int = 10_000,
    ) : CacheEngineConfig {
        override val engineName: String = "in-memory"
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

data class AppConfig(
    val environment: AppEnvironment,
    val port: Int,
    val logLevel: String,
    val database: DatabaseEngineConfig,
    val cache: CacheEngineConfig,
    val jwt: JwtConfig,
    val cors: CorsConfig,
    val rateLimit: RateLimitConfig,
)

/**
 * Fail-fast validation exception thrown before server startup when required environment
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
