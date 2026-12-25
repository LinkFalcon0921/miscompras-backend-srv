package com.miscompras.backend.config

import com.miscompras.backend.contracts.config.BackendFeatureFlag
import com.miscompras.backend.contracts.config.FeatureFlagProvider

/**
 * Default immutable [FeatureFlagProvider] backed by resolved runtime flags from [AppConfig].
 */
class DefaultFeatureFlagProvider(
    private val resolvedFlags: Map<String, Boolean>,
) : FeatureFlagProvider {
    override fun isEnabled(flag: BackendFeatureFlag): Boolean = resolvedFlags[flag.wireKey] ?: flag.defaultEnabled

    override fun isEnabled(
        flagKey: String,
        default: Boolean,
    ): Boolean = resolvedFlags[flagKey.trim().lowercase()] ?: default

    override fun snapshot(): Map<String, Boolean> =
        buildMap {
            BackendFeatureFlag.entries.forEach { flag ->
                put(flag.wireKey, isEnabled(flag))
            }
            resolvedFlags.forEach { (key, value) ->
                put(key, value)
            }
        }
}
