package com.miscompras.backend.contracts.config

import com.miscompras.backend.contracts.common.SafeObjectLogFormatter
import com.miscompras.backend.contracts.common.VersionInfo

/**
 * Security posture flags for JWT, CORS, rate-limiting, forwarded headers, and client attestation.
 */
data class SecurityConfig(
    val jwt: JwtConfig,
    val cors: CorsConfig,
    val rateLimit: RateLimitConfig = RateLimitConfig(),
    val trustForwardedHeaders: Boolean = false,
    val requireClientAttestation: Boolean = false,
)

/**
 * Supported feature flag provider implementations configurable via `.env` chains
 * (`FLAG_PROVIDERS` and `SERVER_FLAG_PROVIDERS`).
 */
enum class FlagProviderKind {
    UNLEASH,
    GROWTHBOOK,
    ENV,
    ;

    val wireName: String
        get() = name.lowercase()

    companion object {
        fun fromString(raw: String): FlagProviderKind {
            val normalized = raw.trim().lowercase()
            return entries.firstOrNull { it.wireName == normalized }
                ?: throw IllegalArgumentException(
                    "Invalid flag provider '$raw'. Expected one of: ${entries.joinToString { it.wireName }}.",
                )
        }

        fun parseList(
            raw: String,
            envVarName: String,
        ): List<FlagProviderKind> {
            val items =
                raw
                    .split(",")
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
            require(items.isNotEmpty()) {
                "$envVarName must contain at least one provider (${entries.joinToString { it.wireName }})."
            }
            return items.map { fromString(it) }.distinct()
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
        SafeObjectLogFormatter.format(
            "UnleashSdkConfig",
            "enabled" to enabled,
            "apiUrl" to apiUrl,
            "apiToken" to apiToken,
            "appName" to appName,
            "instanceId" to instanceId,
            "fetchIntervalSeconds" to fetchIntervalSeconds,
            "connectTimeoutMs" to connectTimeoutMs,
            "readTimeoutMs" to readTimeoutMs,
        )

    companion object {
        const val DEFAULT_APP_NAME: String = VersionInfo.DEFAULT_SERVICE_NAME
        const val DEFAULT_INSTANCE_ID: String = "miscompras-bff-default"
        const val DEFAULT_FETCH_INTERVAL_SECONDS: Long = 15L
        const val DEFAULT_CONNECT_TIMEOUT_MS: Long = 2_000L
        const val DEFAULT_READ_TIMEOUT_MS: Long = 3_000L
    }
}

/**
 * Server-only fail-fast configuration for the dual runtime feature flag provider chains,
 * independent `CLIENT_UNLEASH_*` and `SERVER_UNLEASH_*` SDK configurations,
 * split sticky-key cooldowns (`search_error` vs. `not_found`), bounded resilience cache,
 * and rotatable backend bootstrap secrets. Never exported to `miscompras-shared-core` or clients.
 */
data class FeatureFlagRuntimeConfig(
    val clientProviders: List<FlagProviderKind> = listOf(FlagProviderKind.ENV),
    val serverProviders: List<FlagProviderKind> = listOf(FlagProviderKind.ENV),
    val clientUnleash: UnleashSdkConfig = UnleashSdkConfig(),
    val serverUnleash: UnleashSdkConfig = UnleashSdkConfig(),
    val searchErrorDelayMs: Long = DEFAULT_SEARCH_ERROR_DELAY_MS,
    val notFoundDelayMs: Long = DEFAULT_NOT_FOUND_DELAY_MS,
    val cachePreExpiryRevalidateMs: Long = DEFAULT_PRE_EXPIRY_REVALIDATE_MS,
    val resilienceCacheMaxEntries: Int = DEFAULT_RESILIENCE_CACHE_MAX_ENTRIES,
    val resilienceCacheTtlSeconds: Long = DEFAULT_RESILIENCE_CACHE_TTL_SECONDS,
    val backendBootstrapSecrets: List<String> = emptyList(),
) {
    init {
        require(clientProviders.isNotEmpty()) {
            "FeatureFlagRuntimeConfig.clientProviders (FLAG_PROVIDERS) must not be empty."
        }
        require(serverProviders.isNotEmpty()) {
            "FeatureFlagRuntimeConfig.serverProviders (SERVER_FLAG_PROVIDERS) must not be empty."
        }
        require(FlagProviderKind.GROWTHBOOK !in serverProviders) {
            "SERVER_FLAG_PROVIDERS does not support 'growthbook'. Expected: unleash, env."
        }
        require(searchErrorDelayMs >= 0L) {
            "FeatureFlagRuntimeConfig.searchErrorDelayMs must be >= 0, got $searchErrorDelayMs."
        }
        require(notFoundDelayMs >= 0L) {
            "FeatureFlagRuntimeConfig.notFoundDelayMs must be >= 0, got $notFoundDelayMs."
        }
        require(cachePreExpiryRevalidateMs >= 0L) {
            "FeatureFlagRuntimeConfig.cachePreExpiryRevalidateMs must be >= 0, got $cachePreExpiryRevalidateMs."
        }
        require(resilienceCacheMaxEntries > 0) {
            "FeatureFlagRuntimeConfig.resilienceCacheMaxEntries must be > 0, got $resilienceCacheMaxEntries."
        }
        require(resilienceCacheTtlSeconds > 0L) {
            "FeatureFlagRuntimeConfig.resilienceCacheTtlSeconds must be > 0, got $resilienceCacheTtlSeconds."
        }
        require(backendBootstrapSecrets.all { it.isNotBlank() }) {
            "FeatureFlagRuntimeConfig.backendBootstrapSecrets must not contain blank secrets."
        }
        if (isClientUnleashActive) {
            require(clientUnleash.enabled) {
                "CLIENT_UNLEASH_ENABLED must be true (with CLIENT_UNLEASH_API_URL/TOKEN) when 'unleash' is in FLAG_PROVIDERS."
            }
            clientUnleash.validateCredentials()
        }
        if (isServerUnleashActive) {
            require(serverUnleash.enabled) {
                "SERVER_UNLEASH_ENABLED must be true (with SERVER_UNLEASH_API_URL/TOKEN) when 'unleash' is in SERVER_FLAG_PROVIDERS."
            }
            serverUnleash.validateCredentials()
        }
    }

    /** True whenever client Unleash SDK is enabled via `CLIENT_UNLEASH_ENABLED=true` or `unleash` in `FLAG_PROVIDERS`. */
    val isClientUnleashActive: Boolean
        get() = clientUnleash.enabled || FlagProviderKind.UNLEASH in clientProviders

    /** True whenever server Unleash SDK is enabled via `SERVER_UNLEASH_ENABLED=true` or `unleash` in `SERVER_FLAG_PROVIDERS`. */
    val isServerUnleashActive: Boolean
        get() = serverUnleash.enabled || FlagProviderKind.UNLEASH in serverProviders

    /** True whenever either client or server Unleash SDK is active. */
    val isUnleashActive: Boolean
        get() = isClientUnleashActive || isServerUnleashActive

    /** True whenever GrowthBook is listed in `FLAG_PROVIDERS`. */
    val isGrowthBookActive: Boolean
        get() = FlagProviderKind.GROWTHBOOK in clientProviders

    override fun toString(): String =
        SafeObjectLogFormatter.format(
            "FeatureFlagRuntimeConfig",
            "clientProviders" to clientProviders.joinToString(",") { it.wireName },
            "serverProviders" to serverProviders.joinToString(",") { it.wireName },
            "clientUnleash" to clientUnleash,
            "serverUnleash" to serverUnleash,
            "searchErrorDelayMs" to searchErrorDelayMs,
            "notFoundDelayMs" to notFoundDelayMs,
            "cachePreExpiryRevalidateMs" to cachePreExpiryRevalidateMs,
            "resilienceCacheMaxEntries" to resilienceCacheMaxEntries,
            "resilienceCacheTtlSeconds" to resilienceCacheTtlSeconds,
            "backendBootstrapSecrets" to backendBootstrapSecrets,
        )

    companion object {
        const val DEFAULT_SEARCH_ERROR_DELAY_MS: Long = 30_000L
        const val DEFAULT_NOT_FOUND_DELAY_MS: Long = 1_800_000L
        const val DEFAULT_PRE_EXPIRY_REVALIDATE_MS: Long = 120_000L
        const val DEFAULT_RESILIENCE_CACHE_MAX_ENTRIES: Int = 1_024
        const val DEFAULT_RESILIENCE_CACHE_TTL_SECONDS: Long = 300L
    }
}
