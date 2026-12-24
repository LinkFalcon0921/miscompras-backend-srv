package com.miscompras.backend.config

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

data class DatabaseConfig(
    val url: String,
    val user: String,
    val password: String,
    val maxPoolSize: Int = 10,
)

data class RedisConfig(
    val url: String,
)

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
    val database: DatabaseConfig,
    val redis: RedisConfig,
    val jwt: JwtConfig,
    val cors: CorsConfig,
    val rateLimit: RateLimitConfig,
)
