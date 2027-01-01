package com.miscompras.backend.config

import com.miscompras.backend.contracts.config.BackendFeatureFlag
import com.miscompras.backend.contracts.config.FeatureFlagRuntimeConfig
import com.miscompras.backend.contracts.config.FlagProviderKind
import com.miscompras.backend.contracts.config.PaginationLimitsConfig
import com.miscompras.backend.contracts.config.SseConfig
import com.miscompras.backend.contracts.config.UnleashSdkConfig
import com.miscompras.core.contracts.ApiLimits
import com.miscompras.core.contracts.domain.EnvelopePolicyConfig
import kotlin.time.Duration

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
            resolvedFlags[flag.propertyKey.lowercase()] =
                ctx.parseStrictBoolean(flag.propertyKey, flag.envKey, default = flag.defaultEnabled)
        }
        ctx.source.getAllWithPrefix("server.feature.", "SERVER_FEATURE_").forEach { (rawKey, rawValue) ->
            val trimmed = rawValue.trim().lowercase()
            val normalizedKey = rawKey.trim().lowercase().replace('_', '.')
            when (trimmed) {
                "true", "on" -> resolvedFlags[normalizedKey] = true
                "false", "off" -> resolvedFlags[normalizedKey] = false
                else -> ctx.errors += "Invalid server feature flag '$rawKey'='$rawValue'. Expected true, false, on, or off."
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

        val clientUnleashEnabledExplicit =
            ctx.parseStrictBoolean("unleash.client.enabled", "CLIENT_UNLEASH_ENABLED", default = false)
        val serverUnleashEnabledExplicit =
            ctx.parseStrictBoolean("unleash.server.enabled", "SERVER_UNLEASH_ENABLED", default = false)

        val clientProvidersRaw = ctx.get("flags.providers", "FLAG_PROVIDERS")
        val clientProviders =
            if (clientProvidersRaw != null) {
                runCatching { FlagProviderKind.parseList(clientProvidersRaw, "FLAG_PROVIDERS") }
                    .onFailure { ctx.errors += it.message ?: "Invalid FLAG_PROVIDERS" }
                    .getOrDefault(listOf(FlagProviderKind.ENV))
            } else if (clientUnleashEnabledExplicit) {
                listOf(FlagProviderKind.UNLEASH, FlagProviderKind.ENV)
            } else {
                listOf(FlagProviderKind.ENV)
            }

        val serverProvidersRaw = ctx.get("flags.serverProviders", "SERVER_FLAG_PROVIDERS")
        val serverProviders =
            if (serverProvidersRaw != null) {
                runCatching {
                    val parsed = FlagProviderKind.parseList(serverProvidersRaw, "SERVER_FLAG_PROVIDERS")
                    require(FlagProviderKind.GROWTHBOOK !in parsed) {
                        "SERVER_FLAG_PROVIDERS does not support 'growthbook'. Expected: unleash, env."
                    }
                    parsed
                }.onFailure { ctx.errors += it.message ?: "Invalid SERVER_FLAG_PROVIDERS" }
                    .getOrDefault(listOf(FlagProviderKind.ENV))
            } else if (serverUnleashEnabledExplicit) {
                listOf(FlagProviderKind.UNLEASH, FlagProviderKind.ENV)
            } else {
                listOf(FlagProviderKind.ENV)
            }

        val searchErrorDelayMs =
            parseDurationMs(
                ctx = ctx,
                propertyKey = "flags.providerSearchErrorDelay",
                envKey = "FLAG_PROVIDER_SEARCH_ERROR_DELAY",
                defaultMs = FeatureFlagRuntimeConfig.DEFAULT_SEARCH_ERROR_DELAY_MS,
            )
        val notFoundDelayMs =
            parseDurationMs(
                ctx = ctx,
                propertyKey = "flags.providerNotFoundDelay",
                envKey = "FLAG_PROVIDER_NOT_FOUND_DELAY",
                defaultMs = FeatureFlagRuntimeConfig.DEFAULT_NOT_FOUND_DELAY_MS,
            )
        val preExpiryRevalidateMs =
            parseDurationMs(
                ctx = ctx,
                propertyKey = "flags.cachePreExpiryRevalidate",
                envKey = "FLAGS_CACHE_PRE_EXPIRY_REVALIDATE",
                defaultMs = FeatureFlagRuntimeConfig.DEFAULT_PRE_EXPIRY_REVALIDATE_MS,
            )
        val resilienceCacheMaxEntries =
            ctx.parseInt(
                "flags.resilienceCacheMaxEntries",
                "FLAGS_RESILIENCE_CACHE_MAX_ENTRIES",
                default = FeatureFlagRuntimeConfig.DEFAULT_RESILIENCE_CACHE_MAX_ENTRIES,
                min = 1,
            )
        val resilienceCacheTtlSeconds =
            ctx.parseLong(
                "flags.resilienceCacheTtlSeconds",
                "FLAGS_RESILIENCE_CACHE_TTL_SECONDS",
                default = FeatureFlagRuntimeConfig.DEFAULT_RESILIENCE_CACHE_TTL_SECONDS,
                min = 1L,
            )

        val clientUnleashActive = clientUnleashEnabledExplicit || FlagProviderKind.UNLEASH in clientProviders
        val serverUnleashActive = serverUnleashEnabledExplicit || FlagProviderKind.UNLEASH in serverProviders
        val (clientUnleashConfig, validClientUnleash) =
            loadUnleashSdkConfig(
                ctx = ctx,
                propPrefix = "unleash.client",
                envPrefix = "CLIENT_UNLEASH",
                active = clientUnleashActive,
            )
        val (serverUnleashConfig, validServerUnleash) =
            loadUnleashSdkConfig(
                ctx = ctx,
                propPrefix = "unleash.server",
                envPrefix = "SERVER_UNLEASH",
                active = serverUnleashActive,
            )

        val validServerProviders = FlagProviderKind.GROWTHBOOK !in serverProviders
        val runtimeConfig =
            if (validClientUnleash && validServerUnleash && validServerProviders) {
                FeatureFlagRuntimeConfig(
                    clientProviders = clientProviders,
                    serverProviders = serverProviders,
                    clientUnleash = clientUnleashConfig,
                    serverUnleash = serverUnleashConfig,
                    searchErrorDelayMs = searchErrorDelayMs,
                    notFoundDelayMs = notFoundDelayMs,
                    cachePreExpiryRevalidateMs = preExpiryRevalidateMs,
                    resilienceCacheMaxEntries = resilienceCacheMaxEntries,
                    resilienceCacheTtlSeconds = resilienceCacheTtlSeconds,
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

    private fun loadUnleashSdkConfig(
        ctx: ConfigParsingContext,
        propPrefix: String,
        envPrefix: String,
        active: Boolean,
    ): Pair<UnleashSdkConfig, Boolean> {
        val apiUrl = ctx.get("$propPrefix.apiUrl", "${envPrefix}_API_URL")?.trim()?.takeIf { it.isNotEmpty() }
        val apiToken = ctx.get("$propPrefix.apiToken", "${envPrefix}_API_TOKEN")?.trim()?.takeIf { it.isNotEmpty() }
        val appName =
            ctx.get("$propPrefix.appName", "${envPrefix}_APP_NAME")?.trim()?.takeIf { it.isNotEmpty() }
                ?: UnleashSdkConfig.DEFAULT_APP_NAME
        val instanceId =
            ctx.get("$propPrefix.instanceId", "${envPrefix}_INSTANCE_ID")?.trim()?.takeIf { it.isNotEmpty() }
                ?: UnleashSdkConfig.DEFAULT_INSTANCE_ID
        val fetchIntervalSeconds =
            ctx.parseLong(
                "$propPrefix.fetchIntervalSeconds",
                "${envPrefix}_FETCH_INTERVAL_SECONDS",
                default = UnleashSdkConfig.DEFAULT_FETCH_INTERVAL_SECONDS,
                min = 1L,
            )
        val connectTimeoutMs =
            ctx.parseLong(
                "$propPrefix.connectTimeoutMs",
                "${envPrefix}_CONNECT_TIMEOUT_MS",
                default = UnleashSdkConfig.DEFAULT_CONNECT_TIMEOUT_MS,
                min = 1L,
            )
        val readTimeoutMs =
            ctx.parseLong(
                "$propPrefix.readTimeoutMs",
                "${envPrefix}_READ_TIMEOUT_MS",
                default = UnleashSdkConfig.DEFAULT_READ_TIMEOUT_MS,
                min = 1L,
            )

        if (active) {
            if (apiUrl == null) {
                ctx.errors += "Missing required configuration: $propPrefix.apiUrl (or env ${envPrefix}_API_URL) when Unleash is active."
            } else {
                ctx.validateHttpUrl(apiUrl, "${envPrefix}_API_URL")
            }
            if (apiToken == null) {
                ctx.errors +=
                    "Missing required configuration: $propPrefix.apiToken (or env ${envPrefix}_API_TOKEN) when Unleash is active."
            }
        }

        val valid =
            !active ||
                (
                    apiUrl != null &&
                        apiToken != null &&
                        ctx.errors.none { it.contains("${envPrefix}_API_URL") }
                )

        val config =
            if (valid) {
                UnleashSdkConfig(
                    enabled = active,
                    apiUrl = apiUrl,
                    apiToken = apiToken,
                    appName = appName,
                    instanceId = instanceId,
                    fetchIntervalSeconds = fetchIntervalSeconds,
                    connectTimeoutMs = connectTimeoutMs,
                    readTimeoutMs = readTimeoutMs,
                )
            } else {
                UnleashSdkConfig()
            }
        return config to valid
    }

    private fun parseDurationMs(
        ctx: ConfigParsingContext,
        propertyKey: String,
        envKey: String,
        defaultMs: Long,
    ): Long {
        val raw = ctx.get(propertyKey, envKey)?.trim()?.takeIf { it.isNotEmpty() } ?: return defaultMs
        val parsed =
            runCatching { Duration.parse(raw).inWholeMilliseconds }.getOrElse {
                ctx.errors += "Invalid duration $propertyKey/$envKey='$raw'. Expected e.g. '30s', '30m', '24h', or '0s'."
                return defaultMs
            }
        if (parsed < 0L) {
            ctx.errors += "Invalid duration $propertyKey/$envKey='$raw'. Duration must be >= 0."
            return defaultMs
        }
        return parsed
    }
}
