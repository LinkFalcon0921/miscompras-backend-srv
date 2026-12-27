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
 * Runtime provider mode governing which external or local feature flag source leads the CoR chain.
 */
enum class FlagProviderMode(
    val wireName: String,
) {
    /** Evaluates exclusively from `.properties` / environment variables (`EnvBootstrapFlagProviderLink`). */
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
 * Server-only fail-fast configuration for the runtime feature flag provider chain, snapshot cache,
 * and rotatable backend bootstrap secrets. Never exported to `miscompras-shared-core` or clients.
 */
data class FeatureFlagRuntimeConfig(
    val providerMode: FlagProviderMode = FlagProviderMode.ENV_ONLY,
    val unleash: UnleashSdkConfig = UnleashSdkConfig(),
    val cacheEnabled: Boolean = true,
    val cacheTtlSeconds: Long = 60L,
    val backendBootstrapSecrets: List<String> = emptyList(),
) {
    init {
        require(cacheTtlSeconds > 0L) {
            "FeatureFlagRuntimeConfig.cacheTtlSeconds must be > 0, got $cacheTtlSeconds."
        }
        require(backendBootstrapSecrets.all { it.isNotBlank() }) {
            "FeatureFlagRuntimeConfig.backendBootstrapSecrets must not contain blank secrets."
        }
        if (providerMode == FlagProviderMode.UNLEASH) {
            require(unleash.enabled) {
                "UNLEASH_ENABLED must be true when FLAGS_PROVIDER_MODE=unleash."
            }
            unleash.validateCredentials()
        }
    }

    /** True whenever Unleash SDK is enabled either via `UNLEASH_ENABLED=true` or `FLAGS_PROVIDER_MODE=unleash`. */
    val isUnleashActive: Boolean
        get() = unleash.enabled || providerMode == FlagProviderMode.UNLEASH

    override fun toString(): String =
        SafeObjectLogFormatter.format(
            "FeatureFlagRuntimeConfig",
            "providerMode" to providerMode,
            "unleash" to unleash,
            "cacheEnabled" to cacheEnabled,
            "cacheTtlSeconds" to cacheTtlSeconds,
            "backendBootstrapSecrets" to backendBootstrapSecrets,
        )
}
