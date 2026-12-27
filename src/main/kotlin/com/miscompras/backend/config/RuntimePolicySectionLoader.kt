package com.miscompras.backend.config

import com.miscompras.backend.contracts.config.BackendFeatureFlag
import com.miscompras.backend.contracts.config.FeatureFlagRuntimeConfig
import com.miscompras.backend.contracts.config.FlagProviderMode
import com.miscompras.backend.contracts.config.PaginationLimitsConfig
import com.miscompras.backend.contracts.config.SseConfig
import com.miscompras.backend.contracts.config.UnleashSdkConfig
import com.miscompras.core.contracts.ApiLimits
import com.miscompras.core.contracts.domain.EnvelopePolicyConfig

internal data class RuntimePolicySection(
    val envelopePolicy: EnvelopePolicyConfig,
    val pagination: PaginationLimitsConfig,
    val sse: SseConfig,
    val featureFlags: Map<String, Boolean>,
    val backendBootstrapSecret: String?,
    val featureFlagRuntime: FeatureFlagRuntimeConfig,
)

internal object RuntimePolicySectionLoader {
    fun load(ctx: ConfigParsingContext): RuntimePolicySection {
        val defaultEnvelopePolicy = EnvelopePolicyConfig()
        val e2eeMaxPayloadBytes =
            ctx.parseInt(
                "e2ee.maxPayloadBytes",
                "E2EE_MAX_PAYLOAD_BYTES",
                default = ApiLimits.MAX_ENCRYPTED_PAYLOAD_BYTES,
                min = 1,
            )
        val e2eeAllowedAlgorithms =
            (ctx.get("e2ee.allowedAlgorithms", "E2EE_ALLOWED_ALGORITHMS") ?: "")
                .split(",")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toSet()
                .ifEmpty { defaultEnvelopePolicy.allowedAlgorithms }
        val mediaMaxBlobBytes =
            ctx.parseLong(
                "media.maxBlobBytes",
                "MEDIA_MAX_BLOB_BYTES",
                default = defaultEnvelopePolicy.maxMediaBlobBytes,
                min = 1L,
            )
        val envelopePolicy =
            EnvelopePolicyConfig(
                maxPayloadBytes = e2eeMaxPayloadBytes,
                allowedAlgorithms = e2eeAllowedAlgorithms,
                maxMediaBlobBytes = mediaMaxBlobBytes,
            )

        val paginationDefaultPageSize =
            ctx.parseInt(
                "pagination.defaultPageSize",
                "PAGINATION_DEFAULT_PAGE_SIZE",
                default = 20,
                min = 1,
            )
        val paginationMaxPageSize =
            ctx.parseInt(
                "pagination.maxPageSize",
                "PAGINATION_MAX_PAGE_SIZE",
                default = 100,
                min = 1,
            )
        val paginationMaxOfflineBatch =
            ctx.parseInt(
                "pagination.maxOfflineMutationsBatch",
                "PAGINATION_MAX_OFFLINE_MUTATIONS_BATCH",
                default = 50,
                min = 1,
            )
        if (paginationDefaultPageSize > paginationMaxPageSize) {
            ctx.errors +=
                "Invalid pagination config: defaultPageSize ($paginationDefaultPageSize) must be <= maxPageSize ($paginationMaxPageSize)."
        }
        val paginationConfig =
            if (paginationDefaultPageSize <= paginationMaxPageSize) {
                PaginationLimitsConfig(
                    defaultPageSize = paginationDefaultPageSize,
                    maxPageSize = paginationMaxPageSize,
                    maxOfflineMutationsBatch = paginationMaxOfflineBatch,
                )
            } else {
                PaginationLimitsConfig()
            }

        val sseConfig =
            SseConfig(
                heartbeatIntervalSeconds =
                    ctx.parseLong(
                        "sse.heartbeatIntervalSeconds",
                        "SSE_HEARTBEAT_INTERVAL_SECONDS",
                        default = SseConfig.DEFAULT_HEARTBEAT_INTERVAL_SECONDS,
                        min = 1L,
                    ),
                replayPageLimit =
                    ctx.parseInt(
                        "sse.replayPageLimit",
                        "SSE_REPLAY_PAGE_LIMIT",
                        default = SseConfig.DEFAULT_REPLAY_PAGE_LIMIT,
                        min = 1,
                    ),
            )

        val resolvedFlags = linkedMapOf<String, Boolean>()
        BackendFeatureFlag.entries.forEach { flag ->
            resolvedFlags[flag.wireKey] = ctx.parseStrictBoolean(flag.propertyKey, flag.envKey, default = flag.defaultEnabled)
        }
        ctx.source.getAllWithPrefix("feature.custom.", "FEATURE_CUSTOM_").forEach { (rawKey, rawValue) ->
            val trimmed = rawValue.trim().lowercase()
            when (trimmed) {
                "true", "on" -> resolvedFlags[rawKey] = true
                "false", "off" -> resolvedFlags[rawKey] = false
                else -> ctx.errors += "Invalid custom feature flag '$rawKey'='$rawValue'. Expected true, false, on, or off."
            }
        }

        val backendBootstrapSecret =
            ctx
                .get("bootstrap.backendSecret", "BOOTSTRAP_BACKEND_SECRET")
                ?.trim()
                ?.takeIf { it.isNotEmpty() }

        val backendBootstrapSecrets =
            (ctx.get("bootstrap.backendSecrets", "BOOTSTRAP_BACKEND_SECRETS") ?: "")
                .split(",")
                .map { it.trim() }
                .filter { it.isNotEmpty() }

        val flagProviderModeRaw = ctx.get("flags.providerMode", "FLAGS_PROVIDER_MODE")
        val unleashEnabledExplicit = ctx.parseStrictBoolean("unleash.enabled", "UNLEASH_ENABLED", default = false)
        val flagProviderMode =
            if (flagProviderModeRaw != null) {
                runCatching { FlagProviderMode.fromString(flagProviderModeRaw) }
                    .onFailure { ctx.errors += it.message ?: "Invalid FLAGS_PROVIDER_MODE" }
                    .getOrDefault(FlagProviderMode.ENV_ONLY)
            } else if (unleashEnabledExplicit) {
                FlagProviderMode.UNLEASH
            } else {
                FlagProviderMode.ENV_ONLY
            }

        val unleashActive = unleashEnabledExplicit || flagProviderMode == FlagProviderMode.UNLEASH
        val unleashApiUrl = ctx.get("unleash.apiUrl", "UNLEASH_API_URL")?.trim()?.takeIf { it.isNotEmpty() }
        val unleashApiToken = ctx.get("unleash.apiToken", "UNLEASH_API_TOKEN")?.trim()?.takeIf { it.isNotEmpty() }
        val unleashAppName =
            ctx.get("unleash.appName", "UNLEASH_APP_NAME")?.trim()?.takeIf { it.isNotEmpty() }
                ?: UnleashSdkConfig.DEFAULT_APP_NAME
        val unleashInstanceId =
            ctx.get("unleash.instanceId", "UNLEASH_INSTANCE_ID")?.trim()?.takeIf { it.isNotEmpty() }
                ?: UnleashSdkConfig.DEFAULT_INSTANCE_ID
        val unleashFetchIntervalSeconds =
            ctx.parseLong(
                "unleash.fetchIntervalSeconds",
                "UNLEASH_FETCH_INTERVAL_SECONDS",
                default = UnleashSdkConfig.DEFAULT_FETCH_INTERVAL_SECONDS,
                min = 1L,
            )
        val unleashConnectTimeoutMs =
            ctx.parseLong(
                "unleash.connectTimeoutMs",
                "UNLEASH_CONNECT_TIMEOUT_MS",
                default = UnleashSdkConfig.DEFAULT_CONNECT_TIMEOUT_MS,
                min = 1L,
            )
        val unleashReadTimeoutMs =
            ctx.parseLong(
                "unleash.readTimeoutMs",
                "UNLEASH_READ_TIMEOUT_MS",
                default = UnleashSdkConfig.DEFAULT_READ_TIMEOUT_MS,
                min = 1L,
            )
        val flagCacheEnabled = ctx.parseStrictBoolean("flags.cacheEnabled", "FLAGS_CACHE_ENABLED", default = true)
        val flagCacheTtlSeconds =
            ctx.parseLong("flags.cacheTtlSeconds", "FLAGS_CACHE_TTL_SECONDS", default = 60L, min = 1L)

        if (unleashActive) {
            if (unleashApiUrl == null) {
                ctx.errors += "Missing required configuration: unleash.apiUrl (or env UNLEASH_API_URL) when UNLEASH_ENABLED=true."
            } else {
                ctx.validateHttpUrl(unleashApiUrl, "UNLEASH_API_URL")
            }
            if (unleashApiToken == null) {
                ctx.errors +=
                    "Missing required configuration: unleash.apiToken (or env UNLEASH_API_TOKEN) when UNLEASH_ENABLED=true."
            }
        }

        val validUnleash =
            !unleashActive ||
                (
                    unleashApiUrl != null &&
                        unleashApiToken != null &&
                        ctx.errors.none { it.contains("UNLEASH_API_URL") }
                )

        val runtimeConfig =
            if (validUnleash) {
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
                )
            } else {
                FeatureFlagRuntimeConfig()
            }

        return RuntimePolicySection(
            envelopePolicy = envelopePolicy,
            pagination = paginationConfig,
            sse = sseConfig,
            featureFlags = resolvedFlags.toMap(),
            backendBootstrapSecret = backendBootstrapSecret,
            featureFlagRuntime = runtimeConfig,
        )
    }
}
