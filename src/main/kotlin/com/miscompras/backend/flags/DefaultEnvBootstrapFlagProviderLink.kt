package com.miscompras.backend.flags

import com.miscompras.backend.contracts.config.AppConfig
import com.miscompras.backend.contracts.config.ConfigSource
import com.miscompras.backend.contracts.config.FeatureFlagKeys
import com.miscompras.backend.contracts.config.FlagKeyMapper
import com.miscompras.core.contracts.flags.FlagEnvironmentKeyMapper
import com.miscompras.core.contracts.flags.FlagProviderLink
import com.miscompras.core.contracts.flags.FlagValueParser
import com.miscompras.core.models.CoreJson
import com.miscompras.core.models.FlagEntry
import com.miscompras.core.models.FlagEnvironment
import com.miscompras.core.models.FlagEvaluationContext
import com.miscompras.core.models.FlagPlatform
import com.miscompras.core.models.FlagSnapshot
import com.miscompras.core.models.FlagValue
import com.miscompras.core.models.FlagValueType

/**
 * Default environment/config-backed [FlagProviderLink] (`sourceName = "env-bootstrap"`) serving:
 * - `FlagPlatform.MOBILE`: `snake_case` keys and `FEATURE_*` `.env` overrides.
 * - `FlagPlatform.BACKEND`: dot-separated keys and `SERVER_FEATURE_*` `.env` overrides.
 */
class DefaultEnvBootstrapFlagProviderLink(
    private val appConfig: AppConfig,
    private val configSource: ConfigSource,
    private val environmentKeyMapper: FlagEnvironmentKeyMapper,
    private val flagValueParser: FlagValueParser,
    private val flagSafetyPolicy: FlagSafetyPolicy,
    private val revisionHasher: FlagRevisionHasher,
    private val flagKeyMapper: FlagKeyMapper,
    private val expectedTypes: Map<String, FlagValueType> = emptyMap(),
    private val extraPublicKeys: Set<String> = emptySet(),
) : FlagProviderLink {
    override val sourceName: String = SOURCE_NAME

    private val activeEnvironment: FlagEnvironment =
        environmentKeyMapper.toFlagEnvironment(appConfig.environment)

    private val publicAllowlist: Set<String> =
        flagSafetyPolicy.buildPublicAllowlist(extraPublicKeys)

    private val backendEntries: Map<String, FlagEntry>
    private val mobileEntries: Map<String, FlagEntry>
    private val backendRevision: String
    private val mobileRevision: String

    init {
        val loadedBackend = linkedMapOf<String, FlagEntry>()
        val loadedMobile = linkedMapOf<String, FlagEntry>()

        // 1. Canonical BackendFeatureFlag entries
        FeatureFlagKeys.backendFlags().forEach { flag ->
            val backendKey = flagKeyMapper.canonicalKeyFor(flag, FlagPlatform.BACKEND)
            val backendRaw = configSource.get(flag.propertyKey, flag.envKey)
            val backendEntry =
                if (backendRaw != null) {
                    flagValueParser.parse(backendRaw, FlagValueType.BOOLEAN, sourceName)
                } else {
                    val enabled =
                        appConfig.featureFlags[backendKey]
                            ?: appConfig.featureFlags[flag.name]
                            ?: appConfig.featureFlags[flag.name.lowercase()]
                            ?: flag.defaultEnabled
                    FlagEntry.Resolved(FlagValue.BooleanValue(enabled))
                }
            loadedBackend[backendKey] = backendEntry
        }

        FeatureFlagKeys.clientFlags().forEach { flag ->
            val mobileKey = flagKeyMapper.canonicalKeyFor(flag, FlagPlatform.MOBILE)
            if (mobileKey.lowercase() in publicAllowlist) {
                val mobileEnvKey = flagKeyMapper.toEnvKey(mobileKey, FlagPlatform.MOBILE)
                val mobileRaw = configSource.get(mobileKey, mobileEnvKey)
                val backendKey = flagKeyMapper.canonicalKeyFor(flag, FlagPlatform.BACKEND)
                val mobileEntry =
                    if (mobileRaw != null) {
                        flagValueParser.parse(mobileRaw, FlagValueType.BOOLEAN, sourceName)
                    } else {
                        loadedBackend[backendKey]
                            ?: FlagEntry.Resolved(
                                FlagValue.BooleanValue(
                                    appConfig.featureFlags[mobileKey]
                                        ?: appConfig.featureFlags[flag.name.lowercase()]
                                        ?: flag.defaultEnabled,
                                ),
                            )
                    }
                loadedMobile[mobileKey] = mobileEntry
            }
        }

        val canonicalMobileKeys = FeatureFlagKeys.clientFlags().map { flagKeyMapper.canonicalKeyFor(it, FlagPlatform.MOBILE) }.toSet()
        val canonicalBackendKeys = FeatureFlagKeys.backendFlags().map { flagKeyMapper.canonicalKeyFor(it, FlagPlatform.BACKEND) }.toSet()

        // 2. Dynamic MOBILE overrides from .env (FEATURE_*)
        configSource
            .getAllWithPrefix("mobile.feature.", DefaultFlagKeyMapper.MOBILE_ENV_PREFIX)
            .forEach { (rawKey, rawValue) ->
                val normalizedKey = flagKeyMapper.toProviderKey(rawKey, FlagPlatform.MOBILE)
                if (normalizedKey.isEmpty() ||
                    normalizedKey in canonicalMobileKeys ||
                    flagSafetyPolicy.isProhibitedKey(normalizedKey) ||
                    flagSafetyPolicy.isProhibitedValue(rawValue)
                ) {
                    return@forEach
                }
                val entry = parseWithExpectedType(normalizedKey.lowercase(), rawValue)
                if (normalizedKey.lowercase() in publicAllowlist) {
                    loadedMobile[normalizedKey] = entry
                } else {
                    loadedMobile[normalizedKey] = entry
                }
            }

        // 3. Dynamic BACKEND overrides from .env (SERVER_FEATURE_*)
        configSource
            .getAllWithPrefix("server.feature.", DefaultFlagKeyMapper.BACKEND_ENV_PREFIX)
            .forEach { (rawKey, rawValue) ->
                val normalizedKey = rawKey.trim().lowercase().replace('_', '.')
                if (normalizedKey.isEmpty() ||
                    normalizedKey in canonicalBackendKeys ||
                    flagSafetyPolicy.isProhibitedKey(normalizedKey) ||
                    flagSafetyPolicy.isProhibitedValue(rawValue)
                ) {
                    return@forEach
                }
                val entry = parseWithExpectedType(normalizedKey, rawValue)
                loadedBackend[normalizedKey] = entry
            }

        backendEntries = loadedBackend.toSortedMap()
        mobileEntries = loadedMobile.toSortedMap()
        backendRevision = revisionHasher.computeDeterministicRevision(backendEntries, prefix = "env")
        mobileRevision = revisionHasher.computeDeterministicRevision(mobileEntries, prefix = "env")
    }

    override fun evaluate(
        key: String,
        context: FlagEvaluationContext,
    ): FlagValue? {
        val normalizedKey = flagKeyMapper.toProviderKey(key, context.platform)
        val entry = entriesFor(context.platform)[normalizedKey] ?: return null
        return (entry as? FlagEntry.Resolved)?.data
    }

    override fun evaluateSnapshot(context: FlagEvaluationContext): FlagSnapshot {
        val entries = entriesFor(context.platform)
        val revision = if (context.platform == FlagPlatform.BACKEND) backendRevision else mobileRevision
        return FlagSnapshot(
            environment = activeEnvironment,
            platform = context.platform,
            revision = revision,
            flags = entries,
            source = sourceName,
        )
    }

    private fun parseWithExpectedType(
        normalizedKey: String,
        rawValue: String,
    ): FlagEntry {
        val expected = expectedTypes[normalizedKey]
        return if (expected != null) {
            flagValueParser.parse(rawValue, expected, sourceName)
        } else {
            inferFlatEntry(rawValue)
        }
    }

    private fun entriesFor(platform: FlagPlatform): Map<String, FlagEntry> =
        when (platform) {
            FlagPlatform.MOBILE -> mobileEntries
            FlagPlatform.BACKEND -> backendEntries
        }

    private fun inferFlatEntry(rawValue: String): FlagEntry {
        val trimmed = rawValue.trim()
        when (trimmed.lowercase()) {
            "true" -> return FlagEntry.Resolved(FlagValue.BooleanValue(true))
            "false" -> return FlagEntry.Resolved(FlagValue.BooleanValue(false))
        }
        trimmed.toLongOrNull()?.let { return FlagEntry.Resolved(FlagValue.LongValue(it)) }
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            runCatching { CoreJson.parseToJsonElement(trimmed) }
                .onSuccess { return FlagEntry.Resolved(FlagValue.JsonValue(it)) }
        }
        return FlagEntry.Resolved(FlagValue.StringValue(trimmed))
    }

    companion object {
        const val SOURCE_NAME: String = "env-bootstrap"
    }
}
