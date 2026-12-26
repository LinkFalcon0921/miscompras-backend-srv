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
            when (raw.trim().lowercase()) {
                "postgres", "postgresql" -> POSTGRESQL
                "turso", "tursosql", "turso_libsql", "sqlite" -> TURSO_LIBSQL
                else ->
                    throw IllegalArgumentException(
                        "Invalid DATABASE_ENGINE='$raw'. Expected one of: POSTGRESQL, TURSO (TURSOSQL), SQLITE.",
                    )
            }

        fun fromEnv(
            value: String?,
            default: DatabaseEngine = POSTGRESQL,
        ): DatabaseEngine {
            val trimmed = value?.trim().orEmpty()
            if (trimmed.isEmpty()) return default
            return fromString(trimmed)
        }
    }
}

/** Unified alias for the strongly typed database engine configuration aggregate. */
typealias DatabaseConfig = DatabaseEngineConfig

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
        val flywayUrl: String? = null,
    ) : DatabaseEngineConfig {
        init {
            require(primaryUrl.isNotBlank()) { "Postgres primaryUrl must not be blank." }
            require(user.isNotBlank()) { "Postgres user must not be blank." }
            require(maxPoolSize >= 1) { "Postgres maxPoolSize must be >= 1, got $maxPoolSize." }
        }

        override val engine: DatabaseEngine = DatabaseEngine.POSTGRESQL

        /** Effective JDBC URL used for Flyway migrations, falling back to [primaryUrl]. */
        val effectiveFlywayUrl: String
            get() = flywayUrl?.takeIf { it.isNotBlank() } ?: primaryUrl

        /**
         * Returns `true` when [primaryUrl] targets a transaction pooler on port `:6543`
         * without `prepareThreshold=0`, risking prepared-statement collisions under Supavisor.
         */
        fun isTransactionPoolerWithoutPrepareThresholdZero(): Boolean {
            val lower = primaryUrl.lowercase()
            val targetsPort6543 = TRANSACTION_POOLER_PORT_REGEX.containsMatchIn(lower)
            val hasPrepareThresholdZero = PREPARE_THRESHOLD_ZERO_REGEX.containsMatchIn(lower)
            return targetsPort6543 && !hasPrepareThresholdZero
        }

        companion object {
            const val DEFAULT_POSTGRES_POOL_SIZE: Int = 10
            private val TRANSACTION_POOLER_PORT_REGEX = Regex(""":6543(?:/|\?|$)""")
            private val PREPARE_THRESHOLD_ZERO_REGEX = Regex("""(?:[?&])preparethreshold=0(?:&|$)""")
        }
    }
}

/**
 * Fail-fast configuration for distributed Valkey/Redis state (cache, idempotency,
 * Pub/Sub, and distributed rate limiting) with safe in-memory fallback when [enabled] is false.
 */
data class RedisConfig(
    val enabled: Boolean = false,
    val uri: String = "",
    val connectTimeoutMs: Long = DEFAULT_CONNECT_TIMEOUT_MS,
    val commandTimeoutMs: Long = DEFAULT_COMMAND_TIMEOUT_MS,
    val keyPrefix: String = DEFAULT_KEY_PREFIX,
    val idempotencyInProgressTtlSeconds: Long = DEFAULT_IDEMPOTENCY_IN_PROGRESS_TTL_SECONDS,
    val idempotencyCompletedTtlSeconds: Long = DEFAULT_IDEMPOTENCY_COMPLETED_TTL_SECONDS,
    val defaultCacheTtlSeconds: Long = DEFAULT_CACHE_TTL_SECONDS,
    val inMemoryMaxEntries: Int = DEFAULT_IN_MEMORY_MAX_ENTRIES,
) {
    init {
        if (enabled) {
            require(uri.isNotBlank()) { "RedisConfig.uri must not be blank when enabled=true." }
            require(uri.startsWith("redis://") || uri.startsWith("rediss://")) {
                "RedisConfig.uri must start with 'redis://' or 'rediss://' when enabled=true."
            }
        }
        require(connectTimeoutMs > 0L) {
            "RedisConfig.connectTimeoutMs must be > 0, got $connectTimeoutMs."
        }
        require(commandTimeoutMs > 0L) {
            "RedisConfig.commandTimeoutMs must be > 0, got $commandTimeoutMs."
        }
        require(keyPrefix.isNotBlank() && !keyPrefix.contains(':')) {
            "RedisConfig.keyPrefix must not be blank or contain ':'."
        }
        require(idempotencyInProgressTtlSeconds > 0L) {
            "RedisConfig.idempotencyInProgressTtlSeconds must be > 0, got $idempotencyInProgressTtlSeconds."
        }
        require(idempotencyCompletedTtlSeconds > 0L) {
            "RedisConfig.idempotencyCompletedTtlSeconds must be > 0, got $idempotencyCompletedTtlSeconds."
        }
        require(defaultCacheTtlSeconds > 0L) {
            "RedisConfig.defaultCacheTtlSeconds must be > 0, got $defaultCacheTtlSeconds."
        }
        require(inMemoryMaxEntries > 0) {
            "RedisConfig.inMemoryMaxEntries must be > 0, got $inMemoryMaxEntries."
        }
    }

    companion object {
        const val DEFAULT_CONNECT_TIMEOUT_MS: Long = 2_000L
        const val DEFAULT_COMMAND_TIMEOUT_MS: Long = 1_000L
        const val DEFAULT_KEY_PREFIX: String = "mc"
        const val DEFAULT_IDEMPOTENCY_IN_PROGRESS_TTL_SECONDS: Long = 60L
        const val DEFAULT_IDEMPOTENCY_COMPLETED_TTL_SECONDS: Long = 86_400L
        const val DEFAULT_CACHE_TTL_SECONDS: Long = 300L
        const val DEFAULT_IN_MEMORY_MAX_ENTRIES: Int = 10_000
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

/**
 * JWT verification mode supporting deterministic local/test HMAC-SHA256 and
 * asymmetric OIDC JWKS RS256 (Rauthy) in staging/production (ADR-003).
 */
enum class JwtMode(
    val value: String,
) {
    HMAC("hmac"),
    JWKS("jwks"),
    ;

    companion object {
        fun fromString(raw: String): JwtMode =
            entries.firstOrNull {
                it.value.equals(raw.trim(), ignoreCase = true) ||
                    it.name.equals(raw.trim(), ignoreCase = true)
            } ?: throw IllegalArgumentException(
                "Invalid JWT_MODE='$raw'. Expected one of: ${entries.joinToString { it.value }}",
            )
    }
}

/**
 * Fail-fast SSE streaming configuration for room real-time subscriptions.
 */
data class SseConfig(
    val heartbeatIntervalSeconds: Long = DEFAULT_HEARTBEAT_INTERVAL_SECONDS,
    val replayPageLimit: Int = DEFAULT_REPLAY_PAGE_LIMIT,
) {
    init {
        require(heartbeatIntervalSeconds > 0L) {
            "SseConfig.heartbeatIntervalSeconds must be > 0, got $heartbeatIntervalSeconds."
        }
        require(replayPageLimit > 0) {
            "SseConfig.replayPageLimit must be > 0, got $replayPageLimit."
        }
    }

    companion object {
        const val DEFAULT_HEARTBEAT_INTERVAL_SECONDS: Long = 25L
        const val DEFAULT_REPLAY_PAGE_LIMIT: Int = ApiLimits.MAX_TIMELINE_PAGE_SIZE
    }
}

data class JwtConfig(
    val secret: String = "",
    val issuer: String,
    val audience: String,
    val realm: String = DEFAULT_REALM,
    val expirationSeconds: Long = DEFAULT_EXPIRATION_SECONDS,
    val leewaySeconds: Long = DEFAULT_LEEWAY_SECONDS,
    val mode: JwtMode = JwtMode.HMAC,
    val jwksUrl: String? = null,
    val jwksCacheSize: Long = DEFAULT_JWKS_CACHE_SIZE,
    val jwksCacheTtlSeconds: Long = DEFAULT_JWKS_CACHE_TTL_SECONDS,
    val jwksRateLimitBucketSize: Long = DEFAULT_JWKS_RATE_LIMIT_BUCKET_SIZE,
    val jwksConnectTimeoutMs: Int = DEFAULT_JWKS_CONNECT_TIMEOUT_MS,
    val jwksReadTimeoutMs: Int = DEFAULT_JWKS_READ_TIMEOUT_MS,
) {
    init {
        when (mode) {
            JwtMode.HMAC -> {
                require(secret.encodeToByteArray().size >= MIN_SECRET_BYTES) {
                    "JwtConfig.secret must be at least $MIN_SECRET_BYTES bytes in HMAC mode."
                }
            }

            JwtMode.JWKS -> {
                require(!jwksUrl.isNullOrBlank()) {
                    "JwtConfig.jwksUrl must not be blank in JWKS mode."
                }
                require(jwksUrl.startsWith("https://") || jwksUrl.startsWith("http://")) {
                    "JwtConfig.jwksUrl must start with 'https://' or 'http://' in JWKS mode."
                }
                val authority = jwksUrl.substringAfter("://").substringBefore('/')
                require(authority.isNotBlank() && !jwksUrl.any { it.isWhitespace() }) {
                    "JwtConfig.jwksUrl must be a valid URI with a non-blank host in JWKS mode."
                }
                require(jwksCacheSize > 0L) {
                    "JwtConfig.jwksCacheSize must be > 0, got $jwksCacheSize."
                }
                require(jwksCacheTtlSeconds > 0L) {
                    "JwtConfig.jwksCacheTtlSeconds must be > 0, got $jwksCacheTtlSeconds."
                }
                require(jwksRateLimitBucketSize > 0L) {
                    "JwtConfig.jwksRateLimitBucketSize must be > 0, got $jwksRateLimitBucketSize."
                }
                require(jwksConnectTimeoutMs > 0) {
                    "JwtConfig.jwksConnectTimeoutMs must be > 0, got $jwksConnectTimeoutMs."
                }
                require(jwksReadTimeoutMs > 0) {
                    "JwtConfig.jwksReadTimeoutMs must be > 0, got $jwksReadTimeoutMs."
                }
            }
        }
        require(issuer.isNotBlank()) { "JwtConfig.issuer must not be blank." }
        require(audience.isNotBlank()) { "JwtConfig.audience must not be blank." }
        require(realm.isNotBlank()) { "JwtConfig.realm must not be blank." }
        require(expirationSeconds > 0L) {
            "JwtConfig.expirationSeconds must be > 0, got $expirationSeconds."
        }
        require(leewaySeconds in 0L..MAX_LEEWAY_SECONDS) {
            "JwtConfig.leewaySeconds must be in 0..$MAX_LEEWAY_SECONDS, got $leewaySeconds."
        }
    }

    companion object {
        const val MIN_SECRET_BYTES: Int = 32
        const val DEFAULT_REALM: String = "miscompras-api"
        const val DEFAULT_EXPIRATION_SECONDS: Long = 3600L
        const val DEFAULT_LEEWAY_SECONDS: Long = 0L
        const val MAX_LEEWAY_SECONDS: Long = 5L
        const val DEFAULT_JWKS_CACHE_SIZE: Long = 10L
        const val DEFAULT_JWKS_CACHE_TTL_SECONDS: Long = 3_600L
        const val DEFAULT_JWKS_RATE_LIMIT_BUCKET_SIZE: Long = 10L
        const val DEFAULT_JWKS_CONNECT_TIMEOUT_MS: Int = 2_000
        const val DEFAULT_JWKS_READ_TIMEOUT_MS: Int = 3_000
    }
}

data class CorsConfig(
    val allowedOrigins: List<String>,
    val trustForwardedHeaders: Boolean = true,
) {
    init {
        require(allowedOrigins.isNotEmpty()) { "CorsConfig.allowedOrigins must not be empty." }
        require(allowedOrigins.all { it.isNotBlank() }) {
            "CorsConfig.allowedOrigins must not contain blank origins."
        }
    }
}

data class RateLimitConfig(
    val defaultRequestsPerMinute: Int = DEFAULT_API_RPM,
    val authRequestsPerMinute: Int = DEFAULT_AUTH_RPM,
    val mutationsRequestsPerMinute: Int = DEFAULT_MUTATIONS_RPM,
    val publicBootstrapRequestsPerMinute: Int = DEFAULT_PUBLIC_BOOTSTRAP_RPM,
    val refillPeriodSeconds: Long = DEFAULT_REFILL_PERIOD_SECONDS,
) {
    init {
        require(defaultRequestsPerMinute > 0) {
            "RateLimitConfig.defaultRequestsPerMinute must be > 0, got $defaultRequestsPerMinute."
        }
        require(authRequestsPerMinute > 0) {
            "RateLimitConfig.authRequestsPerMinute must be > 0, got $authRequestsPerMinute."
        }
        require(mutationsRequestsPerMinute > 0) {
            "RateLimitConfig.mutationsRequestsPerMinute must be > 0, got $mutationsRequestsPerMinute."
        }
        require(publicBootstrapRequestsPerMinute > 0) {
            "RateLimitConfig.publicBootstrapRequestsPerMinute must be > 0, got $publicBootstrapRequestsPerMinute."
        }
        require(refillPeriodSeconds > 0L) {
            "RateLimitConfig.refillPeriodSeconds must be > 0, got $refillPeriodSeconds."
        }
    }

    companion object {
        const val DEFAULT_API_RPM: Int = 120
        const val DEFAULT_AUTH_RPM: Int = 20
        const val DEFAULT_MUTATIONS_RPM: Int = 60
        const val DEFAULT_PUBLIC_BOOTSTRAP_RPM: Int = 60
        const val DEFAULT_REFILL_PERIOD_SECONDS: Long = 60L
    }
}

/**
 * Aggregated fail-fast HTTP and JWT security configuration.
 */
data class SecurityConfig(
    val jwt: JwtConfig,
    val cors: CorsConfig,
    val rateLimit: RateLimitConfig = RateLimitConfig(),
    val trustForwardedHeaders: Boolean = cors.trustForwardedHeaders,
)

/**
 * Runtime feature flag provider selection for the BFF Chain of Responsibility.
 */
enum class FlagProviderMode(
    val value: String,
) {
    /** Uses only the deterministic local [EnvBootstrapFlagProviderLink] without outbound network calls. */
    ENV_ONLY("env"),

    /** Enables official Unleash JVM SDK provider -> optional CacheStore -> EnvBootstrap fallback chain. */
    UNLEASH("unleash"),
    ;

    companion object {
        fun fromString(raw: String): FlagProviderMode =
            when (raw.trim().lowercase()) {
                "env", "env_only", "env-bootstrap", "bootstrap" -> ENV_ONLY
                "unleash" -> UNLEASH
                else ->
                    throw IllegalArgumentException(
                        "Invalid FLAGS_PROVIDER_MODE='$raw'. Expected one of: env, unleash.",
                    )
            }
    }
}

/**
 * Server-only fail-fast configuration for the official Unleash JVM SDK (`io.getunleash:unleash-client-java`).
 *
 * Masks [apiToken] in [toString] so credentials can never leak into logs or error reports.
 */
data class UnleashSdkConfig(
    val enabled: Boolean = false,
    val apiUrl: String? = null,
    val apiToken: String? = null,
    val appName: String = DEFAULT_APP_NAME,
    val instanceId: String = DEFAULT_INSTANCE_ID,
    val fetchIntervalSeconds: Long = DEFAULT_FETCH_INTERVAL_SECONDS,
    val connectTimeoutMs: Long = DEFAULT_CONNECT_TIMEOUT_MS,
    val readTimeoutMs: Long = DEFAULT_READ_TIMEOUT_MS,
) {
    init {
        if (enabled) {
            validateCredentials()
        }
        require(appName.isNotBlank()) { "UnleashSdkConfig.appName must not be blank." }
        require(instanceId.isNotBlank()) { "UnleashSdkConfig.instanceId must not be blank." }
        require(fetchIntervalSeconds > 0L) {
            "UnleashSdkConfig.fetchIntervalSeconds must be > 0, got $fetchIntervalSeconds."
        }
        require(connectTimeoutMs > 0L) {
            "UnleashSdkConfig.connectTimeoutMs must be > 0, got $connectTimeoutMs."
        }
        require(readTimeoutMs > 0L) {
            "UnleashSdkConfig.readTimeoutMs must be > 0, got $readTimeoutMs."
        }
    }

    internal fun validateCredentials() {
        require(!apiUrl.isNullOrBlank()) {
            "UnleashSdkConfig.apiUrl must not be blank when Unleash is enabled."
        }
        require(apiUrl.startsWith("https://") || apiUrl.startsWith("http://")) {
            "UnleashSdkConfig.apiUrl must start with 'https://' or 'http://'."
        }
        require(!apiToken.isNullOrBlank()) {
            "UnleashSdkConfig.apiToken must not be blank when Unleash is enabled."
        }
    }

    override fun toString(): String =
        "UnleashSdkConfig(" +
            "enabled=$enabled, " +
            "apiUrl=$apiUrl, " +
            "apiToken=${if (apiToken.isNullOrBlank()) "<empty>" else "***"}, " +
            "appName=$appName, " +
            "instanceId=$instanceId, " +
            "fetchIntervalSeconds=$fetchIntervalSeconds, " +
            "connectTimeoutMs=$connectTimeoutMs, " +
            "readTimeoutMs=$readTimeoutMs" +
            ")"

    companion object {
        const val DEFAULT_APP_NAME: String = VersionInfo.DEFAULT_SERVICE_NAME
        const val DEFAULT_INSTANCE_ID: String = "miscompras-bff-default"
        const val DEFAULT_FETCH_INTERVAL_SECONDS: Long = 15L
        const val DEFAULT_CONNECT_TIMEOUT_MS: Long = 2_000L
        const val DEFAULT_READ_TIMEOUT_MS: Long = 3_000L
    }
}

/**
 * Server-only fail-fast configuration for the runtime feature flag provider chain, snapshot cache,
 * and rotatable backend bootstrap secrets. Never exported to `miscompras-shared-core` or clients.
 */
data class FeatureFlagRuntimeConfig(
    val providerMode: FlagProviderMode = FlagProviderMode.ENV_ONLY,
    val unleash: UnleashSdkConfig = UnleashSdkConfig(),
    val cacheEnabled: Boolean = true,
    val cacheTtlSeconds: Long = DEFAULT_CACHE_TTL_SECONDS,
    val backendBootstrapSecrets: List<String> = emptyList(),
) {
    /** True when Unleash SDK should be initialized either via `UNLEASH_ENABLED=true` or `FLAGS_PROVIDER_MODE=unleash`. */
    val isUnleashActive: Boolean
        get() = unleash.enabled || providerMode == FlagProviderMode.UNLEASH

    init {
        if (isUnleashActive) {
            unleash.validateCredentials()
        }
        require(cacheTtlSeconds > 0L) {
            "FeatureFlagRuntimeConfig.cacheTtlSeconds must be > 0, got $cacheTtlSeconds."
        }
        require(backendBootstrapSecrets.all { it.isNotBlank() }) {
            "FeatureFlagRuntimeConfig.backendBootstrapSecrets must not contain blank entries."
        }
    }

    companion object {
        const val DEFAULT_CACHE_TTL_SECONDS: Long = 30L
    }
}

/**
 * Immutable root configuration aggregate validated fail-fast before server startup.
 */
data class AppConfig(
    val environment: AppEnvironment,
    val port: Int,
    val logLevel: String,
    val database: DatabaseEngineConfig,
    val redis: RedisConfig = RedisConfig(),
    val jwt: JwtConfig,
    val cors: CorsConfig,
    val rateLimit: RateLimitConfig,
    val server: ServerConfig = ServerConfig(port = port, logLevel = logLevel),
    val envelopePolicy: EnvelopePolicyConfig = EnvelopePolicyConfig(),
    val pagination: PaginationLimitsConfig = PaginationLimitsConfig(),
    val sse: SseConfig = SseConfig(),
    val featureFlags: Map<String, Boolean> = emptyMap(),
    val backendBootstrapSecret: String? = null,
    val featureFlagRuntime: FeatureFlagRuntimeConfig = FeatureFlagRuntimeConfig(),
    val versionInfo: VersionInfo =
        VersionInfo(
            serviceVersion = VersionInfo.DEFAULT_SERVICE_VERSION,
            coreVersion = VersionInfo.DEFAULT_CORE_VERSION,
            environment = environment,
        ),
) {
    /** All active non-blank secrets accepted for `platform=BACKEND` bootstrap requests (rotation-ready). */
    val effectiveBackendBootstrapSecrets: List<String>
        get() =
            buildList {
                addAll(featureFlagRuntime.backendBootstrapSecrets)
                backendBootstrapSecret?.trim()?.takeIf { it.isNotEmpty() }?.let { add(it) }
            }.distinct()

    init {
        require(port in 1..65535) { "AppConfig.port must be in 1..65535, got $port." }
        require(logLevel.isNotBlank()) { "AppConfig.logLevel must not be blank." }
        require(!(environment == AppEnvironment.PRODUCTION && cors.allowedOrigins.any { it.trim() == "*" })) {
            "CORS_ALLOWED_ORIGINS cannot contain wildcard '*' in production."
        }
        require(!(environment == AppEnvironment.PRODUCTION && jwt.mode != JwtMode.JWKS)) {
            "JWT_MODE must be 'jwks' in production."
        }
        require(
            !(
                jwt.mode == JwtMode.JWKS &&
                    (environment == AppEnvironment.STAGING || environment == AppEnvironment.PRODUCTION) &&
                    jwt.jwksUrl?.startsWith("https://") != true
            ),
        ) {
            "JWT_JWKS_URL must start with 'https://' in staging and production."
        }
    }

    val security: SecurityConfig
        get() =
            SecurityConfig(
                jwt = jwt,
                cors = cors,
                rateLimit = rateLimit,
                trustForwardedHeaders = cors.trustForwardedHeaders,
            )
}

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
