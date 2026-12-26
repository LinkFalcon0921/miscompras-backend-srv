package com.miscompras.backend.config

import com.miscompras.backend.contracts.common.VersionInfo
import com.miscompras.backend.contracts.config.AppConfig
import com.miscompras.backend.contracts.config.AppEnvironment
import com.miscompras.backend.contracts.config.BackendFeatureFlag
import com.miscompras.backend.contracts.config.ConfigSource
import com.miscompras.backend.contracts.config.ConfigValidationException
import com.miscompras.backend.contracts.config.CorsConfig
import com.miscompras.backend.contracts.config.DatabaseEngine
import com.miscompras.backend.contracts.config.DatabaseEngineConfig
import com.miscompras.backend.contracts.config.EnvConfigLoader
import com.miscompras.backend.contracts.config.FeatureFlagRuntimeConfig
import com.miscompras.backend.contracts.config.FlagProviderMode
import com.miscompras.backend.contracts.config.JwtConfig
import com.miscompras.backend.contracts.config.JwtMode
import com.miscompras.backend.contracts.config.PaginationLimitsConfig
import com.miscompras.backend.contracts.config.RateLimitConfig
import com.miscompras.backend.contracts.config.RedisConfig
import com.miscompras.backend.contracts.config.ServerConfig
import com.miscompras.backend.contracts.config.SseConfig
import com.miscompras.backend.contracts.config.UnleashSdkConfig
import com.miscompras.core.contracts.ApiLimits
import com.miscompras.core.contracts.domain.EnvelopePolicyConfig
import com.miscompras.core.models.DefaultEncryptionAlgorithms
import org.slf4j.LoggerFactory
import java.net.URI

/**
 * Fail-fast hierarchical configuration loader enforcing `.properties` -> `.env`/OS env -> defaults.
 *
 * Never includes secret values in [ConfigValidationException] messages.
 */
class DefaultEnvConfigLoader(
    private val configSource: ConfigSource = DefaultHierarchicalConfigSource(),
) : EnvConfigLoader {
    constructor(envProvider: (String) -> String?) : this(
        configSource =
            DefaultHierarchicalConfigSource(
                propertiesMap = emptyMap(),
                envProvider = envProvider,
                allEnvProvider = { emptyMap() },
            ),
    )

    override fun load(): AppConfig {
        val errors = mutableListOf<String>()

        fun requireNonBlank(
            propertyKey: String,
            envKey: String,
        ): String {
            val value = configSource.get(propertyKey, envKey)
            if (value.isNullOrEmpty()) {
                errors += "Missing required configuration: $propertyKey (or env $envKey)"
                return ""
            }
            return value
        }

        fun parseInt(
            propertyKey: String,
            envKey: String,
            default: Int,
            min: Int = 1,
            max: Int = Int.MAX_VALUE,
        ): Int {
            val raw = configSource.get(propertyKey, envKey) ?: return default
            val parsed = raw.toIntOrNull()
            if (parsed == null || parsed !in min..max) {
                errors += "Invalid $propertyKey/$envKey='$raw'. Expected integer in $min..$max."
                return default
            }
            return parsed
        }

        fun parseLong(
            propertyKey: String,
            envKey: String,
            default: Long,
            min: Long = 1L,
        ): Long {
            val raw = configSource.get(propertyKey, envKey) ?: return default
            val parsed = raw.toLongOrNull()
            if (parsed == null || parsed < min) {
                errors += "Invalid $propertyKey/$envKey='$raw'. Expected long >= $min."
                return default
            }
            return parsed
        }

        fun parseBoolean(
            propertyKey: String,
            envKey: String,
            default: Boolean,
        ): Boolean {
            val raw = configSource.get(propertyKey, envKey) ?: return default
            return when (raw.lowercase()) {
                "true", "1", "yes", "on" -> true
                "false", "0", "no", "off" -> false
                else -> {
                    errors += "Invalid boolean $propertyKey/$envKey='$raw'. Expected true or false."
                    default
                }
            }
        }

        val appEnvRaw = requireNonBlank("app.env", "APP_ENV")
        val environment =
            if (appEnvRaw.isNotEmpty()) {
                runCatching { AppEnvironment.fromString(appEnvRaw) }
                    .onFailure { errors += it.message ?: "Invalid APP_ENV" }
                    .getOrNull()
            } else {
                null
            }

        val host = configSource.get("server.host", "HOST") ?: "0.0.0.0"
        val port = parseInt("server.port", "PORT", default = 8080, min = 1, max = 65535)

        val logLevel = (configSource.get("logging.level", "LOG_LEVEL")?.uppercase()).orEmpty().ifEmpty { "INFO" }
        if (logLevel !in VALID_LOG_LEVELS) {
            errors += "Invalid LOG_LEVEL='$logLevel'. Expected one of: ${VALID_LOG_LEVELS.joinToString()}"
        }

        val dbEngineRaw =
            configSource.get("db.engine", "DATABASE_ENGINE")
                ?: configSource.get("db.engine", "DB_ENGINE")
        val dbEngine =
            runCatching { DatabaseEngine.fromEnv(dbEngineRaw) }
                .onFailure { errors += it.message ?: "Invalid DATABASE_ENGINE" }
                .getOrNull()

        val databaseUrl = requireNonBlank("db.url", "DATABASE_URL")
        val readReplicas =
            configSource
                .get("db.readReplicaUrls", "DATABASE_READ_REPLICA_URLS")
                ?.split(",")
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                .orEmpty()

        val databaseConfig: DatabaseEngineConfig? =
            when (dbEngine) {
                DatabaseEngine.TURSO_LIBSQL -> {
                    if (
                        databaseUrl.isNotEmpty() &&
                        !databaseUrl.startsWith("libsql://") &&
                        !databaseUrl.startsWith("jdbc:libsql:") &&
                        !databaseUrl.startsWith("file:") &&
                        !databaseUrl.startsWith("jdbc:sqlite:")
                    ) {
                        errors += "Invalid DATABASE_URL for turso. Expected 'libsql://', 'jdbc:libsql:', 'file:' or 'jdbc:sqlite:'."
                    }
                    val poolSize =
                        parseInt(
                            "db.pool.maxSize",
                            "DATABASE_MAX_POOL_SIZE",
                            default = DatabaseEngineConfig.Turso.DEFAULT_TURSO_POOL_SIZE,
                        )
                    val busyTimeoutMs =
                        parseLong(
                            "db.turso.busyTimeoutMs",
                            "TURSO_BUSY_TIMEOUT_MS",
                            default = DatabaseEngineConfig.Turso.DEFAULT_BUSY_TIMEOUT_MS,
                            min = 0L,
                        )
                    val enableWal = parseBoolean("db.turso.enableWal", "TURSO_ENABLE_WAL", default = true)
                    val enforceFk = parseBoolean("db.turso.enforceForeignKeys", "TURSO_ENFORCE_FOREIGN_KEYS", default = true)
                    if (databaseUrl.isNotEmpty()) {
                        DatabaseEngineConfig.Turso(
                            primaryUrl = databaseUrl,
                            authToken = configSource.get("db.turso.authToken", "TURSO_AUTH_TOKEN"),
                            embeddedReplicaPath = configSource.get("db.turso.replicaPath", "TURSO_REPLICA_PATH"),
                            maxPoolSize = poolSize,
                            enableWal = enableWal,
                            enforceForeignKeys = enforceFk,
                            busyTimeoutMs = busyTimeoutMs,
                            readReplicaUrls = readReplicas,
                        )
                    } else {
                        null
                    }
                }

                DatabaseEngine.POSTGRESQL -> {
                    if (databaseUrl.isNotEmpty() && !databaseUrl.startsWith("jdbc:postgresql://")) {
                        errors += "Invalid DATABASE_URL. Must start with 'jdbc:postgresql://'."
                    }
                    val flywayDatabaseUrl =
                        configSource
                            .get("db.flyway.url", "FLYWAY_DATABASE_URL")
                            ?.trim()
                            ?.takeIf { it.isNotEmpty() }
                    if (flywayDatabaseUrl != null && !flywayDatabaseUrl.startsWith("jdbc:postgresql://")) {
                        errors += "Invalid FLYWAY_DATABASE_URL. Must start with 'jdbc:postgresql://'."
                    }
                    val databaseUser = requireNonBlank("db.user", "DATABASE_USER")
                    val databasePassword = requireNonBlank("db.password", "DATABASE_PASSWORD")
                    val poolSize =
                        parseInt(
                            "db.pool.maxSize",
                            "DATABASE_MAX_POOL_SIZE",
                            default = DatabaseEngineConfig.Postgres.DEFAULT_POSTGRES_POOL_SIZE,
                        )
                    if (databaseUrl.isNotEmpty() && databaseUser.isNotEmpty()) {
                        DatabaseEngineConfig
                            .Postgres(
                                primaryUrl = databaseUrl,
                                user = databaseUser,
                                password = databasePassword,
                                maxPoolSize = poolSize,
                                readReplicaUrls = readReplicas,
                                flywayUrl = flywayDatabaseUrl,
                            ).also { pg ->
                                if (pg.isTransactionPoolerWithoutPrepareThresholdZero()) {
                                    logger.warn(
                                        "DATABASE_URL targets port :6543 (Supabase Transaction Pooler) without " +
                                            "'prepareThreshold=0'. Add '?prepareThreshold=0' to avoid prepared-statement " +
                                            "collisions with Supavisor.",
                                    )
                                }
                            }
                    } else {
                        null
                    }
                }

                null -> null
            }

        val redisEnabled =
            configSource.get("redis.enabled", "REDIS_ENABLED")?.trim()?.lowercase()?.let { raw ->
                when (raw) {
                    "true", "1", "yes" -> true
                    "false", "0", "no" -> false
                    else -> {
                        errors += "Invalid REDIS_ENABLED='$raw'. Expected boolean (true/false)."
                        false
                    }
                }
            } ?: ((configSource.get("cache.engine", "CACHE_ENGINE")?.trim()?.lowercase()) == "redis")

        val redisUri =
            configSource.get("redis.uri", "REDIS_URI")?.trim()
                ?: configSource.get("cache.redis.url", "REDIS_URL")?.trim()
                ?: ""

        if (redisEnabled && redisUri.isEmpty()) {
            errors += "Missing required configuration property 'redis.uri' or environment variable 'REDIS_URI' when REDIS_ENABLED=true."
        } else if (redisEnabled && !redisUri.startsWith("redis://") && !redisUri.startsWith("rediss://")) {
            errors += "Invalid REDIS_URI. Must start with 'redis://' or 'rediss://'."
        }

        val redisConnectTimeoutMs =
            parseLong(
                "redis.connectTimeoutMs",
                "REDIS_CONNECT_TIMEOUT_MS",
                default = RedisConfig.DEFAULT_CONNECT_TIMEOUT_MS,
            )
        val redisCommandTimeoutMs =
            parseLong(
                "redis.commandTimeoutMs",
                "REDIS_COMMAND_TIMEOUT_MS",
                default = RedisConfig.DEFAULT_COMMAND_TIMEOUT_MS,
            )
        val redisKeyPrefix =
            (configSource.get("redis.keyPrefix", "REDIS_KEY_PREFIX")?.trim())
                ?.takeIf { it.isNotEmpty() }
                ?: RedisConfig.DEFAULT_KEY_PREFIX
        if (redisKeyPrefix.contains(':')) {
            errors += "Invalid REDIS_KEY_PREFIX='$redisKeyPrefix'. Must not contain ':'."
        }
        val idempotencyInProgressTtlSeconds =
            parseLong(
                "redis.idempotencyInProgressTtlSeconds",
                "REDIS_IDEMPOTENCY_IN_PROGRESS_TTL_SECONDS",
                default = RedisConfig.DEFAULT_IDEMPOTENCY_IN_PROGRESS_TTL_SECONDS,
            )
        val idempotencyCompletedTtlSeconds =
            parseLong(
                "redis.idempotencyCompletedTtlSeconds",
                "REDIS_IDEMPOTENCY_COMPLETED_TTL_SECONDS",
                default = RedisConfig.DEFAULT_IDEMPOTENCY_COMPLETED_TTL_SECONDS,
            )
        val defaultCacheTtlSeconds =
            parseLong(
                "redis.defaultCacheTtlSeconds",
                "REDIS_DEFAULT_CACHE_TTL_SECONDS",
                default = RedisConfig.DEFAULT_CACHE_TTL_SECONDS,
            )
        val inMemoryMaxEntries =
            parseInt(
                "cache.inMemory.maxEntries",
                "CACHE_IN_MEMORY_MAX_ENTRIES",
                default = RedisConfig.DEFAULT_IN_MEMORY_MAX_ENTRIES,
            )
        val redisConfig: RedisConfig? =
            if (!redisEnabled || (redisUri.isNotEmpty() && (redisUri.startsWith("redis://") || redisUri.startsWith("rediss://")))) {
                RedisConfig(
                    enabled = redisEnabled,
                    uri = redisUri,
                    connectTimeoutMs = redisConnectTimeoutMs,
                    commandTimeoutMs = redisCommandTimeoutMs,
                    keyPrefix = redisKeyPrefix,
                    idempotencyInProgressTtlSeconds = idempotencyInProgressTtlSeconds,
                    idempotencyCompletedTtlSeconds = idempotencyCompletedTtlSeconds,
                    defaultCacheTtlSeconds = defaultCacheTtlSeconds,
                    inMemoryMaxEntries = inMemoryMaxEntries,
                )
            } else {
                null
            }

        val jwtModeRaw = configSource.get("jwt.mode", "JWT_MODE") ?: JwtMode.HMAC.value
        val jwtMode =
            runCatching { JwtMode.fromString(jwtModeRaw) }
                .onFailure { errors += it.message ?: "Invalid JWT_MODE" }
                .getOrNull()

        if (environment == AppEnvironment.PRODUCTION && jwtMode != null && jwtMode != JwtMode.JWKS) {
            errors += "JWT_MODE must be 'jwks' in production."
        }

        val jwtSecret =
            if (jwtMode == JwtMode.HMAC) {
                requireNonBlank("jwt.secret", "JWT_SECRET").also { secret ->
                    if (secret.isNotEmpty() && secret.encodeToByteArray().size < JwtConfig.MIN_SECRET_BYTES) {
                        errors += "JWT_SECRET must be at least ${JwtConfig.MIN_SECRET_BYTES} bytes long."
                    }
                }
            } else {
                configSource.get("jwt.secret", "JWT_SECRET").orEmpty()
            }

        val jwtJwksUrl =
            if (jwtMode == JwtMode.JWKS) {
                requireNonBlank("jwt.jwksUrl", "JWT_JWKS_URL").also { url ->
                    if (url.isNotEmpty()) {
                        val parsedUri = runCatching { URI(url) }.getOrNull()
                        val scheme = parsedUri?.scheme?.lowercase()
                        val host = parsedUri?.host
                        if (parsedUri == null || host.isNullOrBlank() || (scheme != "https" && scheme != "http")) {
                            errors += "Invalid JWT_JWKS_URL. Must be a valid http(s) URI with a host."
                        } else if (
                            (environment == AppEnvironment.STAGING || environment == AppEnvironment.PRODUCTION) &&
                            scheme != "https"
                        ) {
                            errors += "JWT_JWKS_URL must use 'https://' in staging and production."
                        }
                    }
                }
            } else {
                configSource.get("jwt.jwksUrl", "JWT_JWKS_URL")
            }

        val jwtJwksCacheSize =
            parseLong(
                "jwt.jwksCacheSize",
                "JWT_JWKS_CACHE_SIZE",
                default = JwtConfig.DEFAULT_JWKS_CACHE_SIZE,
            )
        val jwtJwksCacheTtlSeconds =
            parseLong(
                "jwt.jwksCacheTtlSeconds",
                "JWT_JWKS_CACHE_TTL_SECONDS",
                default = JwtConfig.DEFAULT_JWKS_CACHE_TTL_SECONDS,
            )
        val jwtJwksRateLimitBucketSize =
            parseLong(
                "jwt.jwksRateLimitBucketSize",
                "JWT_JWKS_RATE_LIMIT_BUCKET_SIZE",
                default = JwtConfig.DEFAULT_JWKS_RATE_LIMIT_BUCKET_SIZE,
            )
        val jwtJwksConnectTimeoutMs =
            parseInt(
                "jwt.jwksConnectTimeoutMs",
                "JWT_JWKS_CONNECT_TIMEOUT_MS",
                default = JwtConfig.DEFAULT_JWKS_CONNECT_TIMEOUT_MS,
            )
        val jwtJwksReadTimeoutMs =
            parseInt(
                "jwt.jwksReadTimeoutMs",
                "JWT_JWKS_READ_TIMEOUT_MS",
                default = JwtConfig.DEFAULT_JWKS_READ_TIMEOUT_MS,
            )

        val jwtIssuer = requireNonBlank("jwt.issuer", "JWT_ISSUER")
        val jwtAudience = requireNonBlank("jwt.audience", "JWT_AUDIENCE")
        val jwtRealm = configSource.get("jwt.realm", "JWT_REALM") ?: JwtConfig.DEFAULT_REALM
        val jwtExpirationSeconds =
            parseLong(
                "jwt.expirationSeconds",
                "JWT_EXPIRATION_SECONDS",
                default = JwtConfig.DEFAULT_EXPIRATION_SECONDS,
            )
        val jwtLeewaySeconds =
            parseLong(
                "jwt.leewaySeconds",
                "JWT_LEEWAY_SECONDS",
                default = JwtConfig.DEFAULT_LEEWAY_SECONDS,
                min = 0L,
            )
        if (jwtLeewaySeconds > JwtConfig.MAX_LEEWAY_SECONDS) {
            errors +=
                "Invalid jwt.leewaySeconds/JWT_LEEWAY_SECONDS='$jwtLeewaySeconds'. " +
                "Expected value in 0..${JwtConfig.MAX_LEEWAY_SECONDS}."
        }

        val sseHeartbeatIntervalSeconds =
            parseLong(
                "sse.heartbeatIntervalSeconds",
                "SSE_HEARTBEAT_INTERVAL_SECONDS",
                default = SseConfig.DEFAULT_HEARTBEAT_INTERVAL_SECONDS,
            )
        val sseReplayPageLimit =
            parseInt(
                "sse.replayPageLimit",
                "SSE_REPLAY_PAGE_LIMIT",
                default = SseConfig.DEFAULT_REPLAY_PAGE_LIMIT,
            )

        val corsRaw = requireNonBlank("cors.allowedOrigins", "CORS_ALLOWED_ORIGINS")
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
        val trustForwardedHeaders =
            parseBoolean(
                "http.trustForwardedHeaders",
                "HTTP_TRUST_FORWARDED_HEADERS",
                default = environment != AppEnvironment.LOCAL,
            )

        val defaultRpm =
            parseInt(
                "rateLimit.defaultRpm",
                "RATE_LIMIT_DEFAULT_RPM",
                default = RateLimitConfig.DEFAULT_API_RPM,
            )
        val authRpm =
            parseInt(
                "rateLimit.authRpm",
                "RATE_LIMIT_AUTH_RPM",
                default = RateLimitConfig.DEFAULT_AUTH_RPM,
            )
        val mutationsRpm =
            parseInt(
                "rateLimit.mutationsRpm",
                "RATE_LIMIT_MUTATIONS_RPM",
                default = RateLimitConfig.DEFAULT_MUTATIONS_RPM,
            )
        val publicBootstrapRpm =
            parseInt(
                "rateLimit.publicBootstrapRpm",
                "RATE_LIMIT_PUBLIC_BOOTSTRAP_RPM",
                default = RateLimitConfig.DEFAULT_PUBLIC_BOOTSTRAP_RPM,
            )
        val refillPeriodSeconds =
            parseLong(
                "rateLimit.refillPeriodSeconds",
                "RATE_LIMIT_REFILL_PERIOD_SECONDS",
                default = RateLimitConfig.DEFAULT_REFILL_PERIOD_SECONDS,
            )

        // Configurable E2EE EnvelopePolicyConfig (.properties -> env -> ApiLimits/DefaultEncryptionAlgorithms fallback)
        val minKeyVersion = parseInt("e2ee.minKeyVersion", "E2EE_MIN_KEY_VERSION", default = ApiLimits.MIN_KEY_VERSION)
        val maxSchemaVersion =
            parseInt("e2ee.maxSchemaVersion", "E2EE_MAX_SCHEMA_VERSION", default = ApiLimits.CURRENT_ENVELOPE_SCHEMA_VERSION)
        val maxPayloadBytes =
            parseInt("e2ee.maxPayloadBytes", "E2EE_MAX_PAYLOAD_BYTES", default = ApiLimits.MAX_ENCRYPTED_PAYLOAD_BYTES)
        val maxMediaBlobBytes =
            parseLong("media.maxBlobBytes", "MEDIA_MAX_BLOB_BYTES", default = ApiLimits.DEFAULT_MAX_MEDIA_BLOB_BYTES)
        val allowedAlgorithmsRaw = configSource.get("e2ee.allowedAlgorithms", "E2EE_ALLOWED_ALGORITHMS")
        val allowedAlgorithms =
            if (allowedAlgorithmsRaw != null) {
                allowedAlgorithmsRaw
                    .split(",")
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .toSet()
                    .also { parsed ->
                        if (parsed.isEmpty()) {
                            errors += "e2ee.allowedAlgorithms / E2EE_ALLOWED_ALGORITHMS must not be empty."
                        }
                    }
            } else {
                DefaultEncryptionAlgorithms.ALL
            }

        // Configurable pagination & offline reconcile limits
        val defaultPageSize =
            parseInt("pagination.defaultPageSize", "PAGINATION_DEFAULT_PAGE_SIZE", default = ApiLimits.DEFAULT_TIMELINE_PAGE_SIZE)
        val maxPageSize =
            parseInt("pagination.maxPageSize", "PAGINATION_MAX_PAGE_SIZE", default = ApiLimits.MAX_TIMELINE_PAGE_SIZE)
        if (maxPageSize < defaultPageSize) {
            errors += "pagination.maxPageSize ($maxPageSize) must be >= pagination.defaultPageSize ($defaultPageSize)."
        }
        val maxOfflineBatch =
            parseInt(
                "pagination.maxOfflineMutationsBatch",
                "PAGINATION_MAX_OFFLINE_MUTATIONS_BATCH",
                default = ApiLimits.MAX_OFFLINE_MUTATIONS_BATCH,
            )

        // Configurable Feature Flags (standard + custom)
        val resolvedFlags = linkedMapOf<String, Boolean>()
        BackendFeatureFlag.entries.forEach { flag ->
            resolvedFlags[flag.wireKey] = parseBoolean(flag.propertyKey, flag.envKey, flag.defaultEnabled)
        }
        configSource.getAllWithPrefix("feature.custom.", "FEATURE_CUSTOM_").forEach { (key, rawValue) ->
            when (rawValue.lowercase()) {
                "true", "1", "yes", "on" -> resolvedFlags[key] = true
                "false", "0", "no", "off" -> resolvedFlags[key] = false
                else -> errors += "Invalid boolean custom feature flag '$key'='$rawValue'."
            }
        }

        val backendBootstrapSecret =
            configSource.get("bootstrap.backendSecret", "BOOTSTRAP_BACKEND_SECRET")
        val backendBootstrapSecrets =
            configSource
                .get("bootstrap.backendSecrets", "BOOTSTRAP_BACKEND_SECRETS")
                ?.split(',')
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                .orEmpty()

        val flagProviderModeRaw = configSource.get("flags.provider.mode", "FLAGS_PROVIDER_MODE") ?: "env"
        val flagProviderMode =
            runCatching { FlagProviderMode.fromString(flagProviderModeRaw) }
                .onFailure { errors += it.message ?: "Invalid FLAGS_PROVIDER_MODE" }
                .getOrDefault(FlagProviderMode.ENV_ONLY)

        val unleashEnabled = parseBoolean("unleash.enabled", "UNLEASH_ENABLED", default = false)
        val unleashApiUrl = configSource.get("unleash.apiUrl", "UNLEASH_API_URL")
        val unleashApiToken = configSource.get("unleash.apiToken", "UNLEASH_API_TOKEN")
        val unleashAppName =
            configSource.get("unleash.appName", "UNLEASH_APP_NAME")
                ?: UnleashSdkConfig.DEFAULT_APP_NAME
        val unleashInstanceId =
            configSource.get("unleash.instanceId", "UNLEASH_INSTANCE_ID")
                ?: "$unleashAppName-${environment?.value ?: "default"}"
        val unleashFetchIntervalSeconds =
            parseLong(
                "unleash.fetchIntervalSeconds",
                "UNLEASH_FETCH_INTERVAL_SECONDS",
                default = UnleashSdkConfig.DEFAULT_FETCH_INTERVAL_SECONDS,
                min = 1L,
            )
        val unleashConnectTimeoutMs =
            parseLong(
                "unleash.connectTimeoutMs",
                "UNLEASH_CONNECT_TIMEOUT_MS",
                default = UnleashSdkConfig.DEFAULT_CONNECT_TIMEOUT_MS,
                min = 100L,
            )
        val unleashReadTimeoutMs =
            parseLong(
                "unleash.readTimeoutMs",
                "UNLEASH_READ_TIMEOUT_MS",
                default = UnleashSdkConfig.DEFAULT_READ_TIMEOUT_MS,
                min = 100L,
            )
        val flagCacheEnabled = parseBoolean("flags.cache.enabled", "FLAGS_CACHE_ENABLED", default = true)
        val flagCacheTtlSeconds =
            parseLong(
                "flags.cache.ttlSeconds",
                "FLAGS_CACHE_TTL_SECONDS",
                default = FeatureFlagRuntimeConfig.DEFAULT_CACHE_TTL_SECONDS,
                min = 1L,
            )
        val unleashActive = unleashEnabled || flagProviderMode == FlagProviderMode.UNLEASH
        if (unleashActive) {
            if (unleashApiUrl.isNullOrBlank()) {
                errors +=
                    "Missing required configuration: unleash.apiUrl (or env UNLEASH_API_URL) when Unleash is enabled."
            } else if (!unleashApiUrl.startsWith("https://") && !unleashApiUrl.startsWith("http://")) {
                errors += "Invalid unleash.apiUrl / UNLEASH_API_URL: must start with 'https://' or 'http://'."
            }
            if (unleashApiToken.isNullOrBlank()) {
                errors +=
                    "Missing required configuration: unleash.apiToken (or env UNLEASH_API_TOKEN) when Unleash is enabled."
            }
        }

        val serviceVersion = configSource.get("app.version", "APP_VERSION") ?: VersionInfo.DEFAULT_SERVICE_VERSION
        val coreVersion = configSource.get("core.version", "CORE_VERSION") ?: VersionInfo.DEFAULT_CORE_VERSION
        val commitSha = configSource.get("app.commitSha", "APP_COMMIT_SHA")

        if (errors.isNotEmpty()) {
            throw ConfigValidationException(errors)
        }

        val resolvedEnv = requireNotNull(environment)
        return AppConfig(
            environment = resolvedEnv,
            port = port,
            logLevel = logLevel,
            database = requireNotNull(databaseConfig),
            redis = requireNotNull(redisConfig),
            jwt =
                JwtConfig(
                    secret = jwtSecret,
                    issuer = jwtIssuer,
                    audience = jwtAudience,
                    realm = jwtRealm,
                    expirationSeconds = jwtExpirationSeconds,
                    leewaySeconds = jwtLeewaySeconds,
                    mode = requireNotNull(jwtMode),
                    jwksUrl = jwtJwksUrl?.takeIf { it.isNotBlank() },
                    jwksCacheSize = jwtJwksCacheSize,
                    jwksCacheTtlSeconds = jwtJwksCacheTtlSeconds,
                    jwksRateLimitBucketSize = jwtJwksRateLimitBucketSize,
                    jwksConnectTimeoutMs = jwtJwksConnectTimeoutMs,
                    jwksReadTimeoutMs = jwtJwksReadTimeoutMs,
                ),
            cors =
                CorsConfig(
                    allowedOrigins = allowedOrigins,
                    trustForwardedHeaders = trustForwardedHeaders,
                ),
            rateLimit =
                RateLimitConfig(
                    defaultRequestsPerMinute = defaultRpm,
                    authRequestsPerMinute = authRpm,
                    mutationsRequestsPerMinute = mutationsRpm,
                    publicBootstrapRequestsPerMinute = publicBootstrapRpm,
                    refillPeriodSeconds = refillPeriodSeconds,
                ),
            server = ServerConfig(host = host, port = port, logLevel = logLevel),
            envelopePolicy =
                EnvelopePolicyConfig(
                    minKeyVersion = minKeyVersion,
                    maxSupportedSchemaVersion = maxSchemaVersion,
                    maxPayloadBytes = maxPayloadBytes,
                    maxMediaBlobBytes = maxMediaBlobBytes,
                    allowedAlgorithms = allowedAlgorithms,
                ),
            pagination =
                PaginationLimitsConfig(
                    defaultPageSize = defaultPageSize,
                    maxPageSize = maxPageSize,
                    maxOfflineMutationsBatch = maxOfflineBatch,
                ),
            sse =
                SseConfig(
                    heartbeatIntervalSeconds = sseHeartbeatIntervalSeconds,
                    replayPageLimit = sseReplayPageLimit,
                ),
            featureFlags = resolvedFlags.toMap(),
            backendBootstrapSecret = backendBootstrapSecret,
            featureFlagRuntime =
                FeatureFlagRuntimeConfig(
                    providerMode = flagProviderMode,
                    unleash =
                        UnleashSdkConfig(
                            enabled = unleashActive,
                            apiUrl = unleashApiUrl,
                            apiToken = unleashApiToken,
                            appName = unleashAppName,
                            instanceId = unleashInstanceId,
                            fetchIntervalSeconds = unleashFetchIntervalSeconds,
                            connectTimeoutMs = unleashConnectTimeoutMs,
                            readTimeoutMs = unleashReadTimeoutMs,
                        ),
                    cacheEnabled = flagCacheEnabled,
                    cacheTtlSeconds = flagCacheTtlSeconds,
                    backendBootstrapSecrets = backendBootstrapSecrets,
                ),
            versionInfo =
                VersionInfo(
                    serviceVersion = serviceVersion,
                    coreVersion = coreVersion,
                    environment = resolvedEnv,
                    commitSha = commitSha,
                ),
        )
    }

    private companion object {
        val logger = LoggerFactory.getLogger(DefaultEnvConfigLoader::class.java)
        val VALID_LOG_LEVELS = setOf("TRACE", "DEBUG", "INFO", "WARN", "ERROR")
    }
}
