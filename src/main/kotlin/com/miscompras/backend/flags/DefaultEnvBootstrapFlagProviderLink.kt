package com.miscompras.backend.flags

import com.miscompras.backend.contracts.config.AppConfig
import com.miscompras.backend.contracts.config.BackendFeatureFlag
import com.miscompras.backend.contracts.config.ConfigSource
import com.miscompras.core.contracts.flags.FlagEnvironmentKeyMapper
import com.miscompras.core.contracts.flags.FlagErrorCodes
import com.miscompras.core.contracts.flags.FlagProviderLink
import com.miscompras.core.contracts.flags.FlagValueParser
import com.miscompras.core.models.CoreJson
import com.miscompras.core.models.FlagEntry
import com.miscompras.core.models.FlagEntryError
import com.miscompras.core.models.FlagEnvironment
import com.miscompras.core.models.FlagEvaluationContext
import com.miscompras.core.models.FlagPlatform
import com.miscompras.core.models.FlagSnapshot
import com.miscompras.core.models.FlagValue
import com.miscompras.core.models.FlagValueType

/**
 * Default environment/config-backed [FlagProviderLink] (`sourceName = "env-bootstrap"`) serving
 * canonical [BackendFeatureFlag] keys and optional custom runtime flags as **exact flat keys**
 * (e.g., `"sse_realtime_enabled"`) without forced action or scope prefixes and without external SDKs.
 */
class DefaultEnvBootstrapFlagProviderLink(
    private val appConfig: AppConfig,
    private val configSource: ConfigSource,
    private val environmentKeyMapper: FlagEnvironmentKeyMapper,
    private val flagValueParser: FlagValueParser,
    private val flagSafetyPolicy: FlagSafetyPolicy,
    private val revisionHasher: FlagRevisionHasher,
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

        // 1. Canonical BackendFeatureFlag entries using exact flat wireKey
        BackendFeatureFlag.entries.forEach { flag ->
            val rawOverride = configSource.get(flag.propertyKey, flag.envKey)
            val entry =
                if (rawOverride != null) {
                    flagValueParser.parse(rawOverride, FlagValueType.BOOLEAN, sourceName)
                } else {
                    val enabled = appConfig.featureFlags[flag.wireKey] ?: flag.defaultEnabled
                    FlagEntry.Resolved(FlagValue.BooleanValue(enabled))
                }
            loadedBackend[flag.wireKey] = entry
            if (flag.wireKey in publicAllowlist) {
                loadedMobile[flag.wireKey] = entry
            }
        }

        // 2. Custom boolean flags already resolved in AppConfig.featureFlags (exact flat keys)
        val canonicalWireKeys = BackendFeatureFlag.entries.map { it.wireKey }.toSet()
        appConfig.featureFlags
            .filterKeys { it !in canonicalWireKeys && !flagSafetyPolicy.isProhibitedKey(it) }
            .forEach { (key, enabled) ->
                val normalized = key.trim().lowercase()
                val expected = expectedTypes[normalized]
                val entry =
                    if (expected != null && expected != FlagValueType.BOOLEAN) {
                        FlagEntry.Failed(
                            FlagEntryError(
                                code = FlagErrorCodes.FLAG_TYPE_MISMATCH,
                                reason = "Configured flag value does not match expected type.",
                                details =
                                    mapOf(
                                        "expected_type" to expected.wireName,
                                        "actual_type" to FlagValueType.BOOLEAN.wireName,
                                        "source" to sourceName,
                                    ),
                            ),
                        )
                    } else {
                        FlagEntry.Resolved(FlagValue.BooleanValue(enabled))
                    }
                loadedBackend[normalized] = entry
                if (normalized in publicAllowlist) {
                    loadedMobile[normalized] = entry
                }
            }

        // 3. Optional flat runtime overrides from ConfigSource (feature.custom.* / FEATURE_CUSTOM_*)
        configSource
            .getAllWithPrefix("feature.custom.", "FEATURE_CUSTOM_")
            .forEach { (rawKey, rawValue) ->
                val normalizedKey = rawKey.trim().lowercase()
                if (flagSafetyPolicy.isProhibitedKey(normalizedKey) || flagSafetyPolicy.isProhibitedValue(rawValue)) {
                    return@forEach
                }
                val expected = expectedTypes[normalizedKey]
                val entry =
                    if (expected != null) {
                        flagValueParser.parse(rawValue, expected, sourceName)
                    } else {
                        inferFlatEntry(rawValue)
                    }
                loadedBackend[normalizedKey] = entry
                if (normalizedKey in publicAllowlist) {
                    loadedMobile[normalizedKey] = entry
                }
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
        val normalizedKey = key.trim().lowercase()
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
