package com.miscompras.backend.config

class ConfigValidationException(
    val errors: List<String>,
) : IllegalStateException(
        "Application configuration failed fail-fast validation:\n" +
            errors.joinToString(separator = "\n") { " - $it" },
    )

class DefaultEnvConfigLoader(
    private val envProvider: (String) -> String? = System::getenv,
) : EnvConfigLoader {
    override fun load(): AppConfig {
        val errors = mutableListOf<String>()

        fun requireNonBlank(name: String): String {
            val value = envProvider(name)?.trim()
            if (value.isNullOrEmpty()) {
                errors += "Missing required environment variable: $name"
                return ""
            }
            return value
        }

        val appEnvRaw = requireNonBlank("APP_ENV")
        val environment =
            if (appEnvRaw.isNotEmpty()) {
                runCatching { AppEnvironment.fromString(appEnvRaw) }
                    .onFailure { errors += it.message ?: "Invalid APP_ENV" }
                    .getOrNull()
            } else {
                null
            }

        val portRaw = envProvider("PORT")?.trim() ?: "8080"
        val port = portRaw.toIntOrNull()
        if (port == null || port !in 1..65535) {
            errors += "Invalid PORT='$portRaw'. Must be an integer between 1 and 65535."
        }

        val logLevel = (envProvider("LOG_LEVEL")?.trim()?.uppercase()).orEmpty().ifEmpty { "INFO" }
        if (logLevel !in VALID_LOG_LEVELS) {
            errors += "Invalid LOG_LEVEL='$logLevel'. Expected one of: ${VALID_LOG_LEVELS.joinToString()}"
        }

        val databaseUrl = requireNonBlank("DATABASE_URL")
        if (databaseUrl.isNotEmpty() && !databaseUrl.startsWith("jdbc:postgresql://")) {
            errors += "Invalid DATABASE_URL. Must start with 'jdbc:postgresql://'."
        }
        val databaseUser = requireNonBlank("DATABASE_USER")
        val databasePassword = requireNonBlank("DATABASE_PASSWORD")

        val redisUrl = requireNonBlank("REDIS_URL")
        if (redisUrl.isNotEmpty() && !redisUrl.startsWith("redis://") && !redisUrl.startsWith("rediss://")) {
            errors += "Invalid REDIS_URL. Must start with 'redis://' or 'rediss://'."
        }

        val jwtSecret = requireNonBlank("JWT_SECRET")
        if (jwtSecret.isNotEmpty() && jwtSecret.length < MIN_JWT_SECRET_LENGTH) {
            errors += "JWT_SECRET must be at least $MIN_JWT_SECRET_LENGTH characters long."
        }
        val jwtIssuer = requireNonBlank("JWT_ISSUER")
        val jwtAudience = requireNonBlank("JWT_AUDIENCE")

        val corsRaw = requireNonBlank("CORS_ALLOWED_ORIGINS")
        val allowedOrigins =
            corsRaw
                .split(",")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
        if (corsRaw.isNotEmpty() && allowedOrigins.isEmpty()) {
            errors += "CORS_ALLOWED_ORIGINS must contain at least one valid origin."
        }
        if (environment == AppEnvironment.PRODUCTION && allowedOrigins.any { it == "*" }) {
            errors += "CORS_ALLOWED_ORIGINS cannot contain wildcard '*' in production."
        }

        val rpmRaw = envProvider("RATE_LIMIT_DEFAULT_RPM")?.trim() ?: "120"
        val defaultRpm = rpmRaw.toIntOrNull()
        if (defaultRpm == null || defaultRpm <= 0) {
            errors += "Invalid RATE_LIMIT_DEFAULT_RPM='$rpmRaw'. Must be a positive integer."
        }

        if (errors.isNotEmpty()) {
            throw ConfigValidationException(errors)
        }

        return AppConfig(
            environment = requireNotNull(environment),
            port = requireNotNull(port),
            logLevel = logLevel,
            database =
                DatabaseConfig(
                    url = databaseUrl,
                    user = databaseUser,
                    password = databasePassword,
                ),
            redis = RedisConfig(url = redisUrl),
            jwt =
                JwtConfig(
                    secret = jwtSecret,
                    issuer = jwtIssuer,
                    audience = jwtAudience,
                ),
            cors = CorsConfig(allowedOrigins = allowedOrigins),
            rateLimit = RateLimitConfig(defaultRequestsPerMinute = requireNotNull(defaultRpm)),
        )
    }

    private companion object {
        const val MIN_JWT_SECRET_LENGTH = 32
        val VALID_LOG_LEVELS = setOf("TRACE", "DEBUG", "INFO", "WARN", "ERROR")
    }
}
