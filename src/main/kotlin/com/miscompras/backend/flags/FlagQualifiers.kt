package com.miscompras.backend.flags

import com.miscompras.backend.contracts.config.AppEnvironment
import com.miscompras.backend.contracts.config.ConfigSource
import com.miscompras.core.contracts.flags.FlagEnvironmentKeyMapper
import com.miscompras.core.models.FlagEnvironment

/**
 * Named Koin qualifiers for feature flag DI bindings.
 */
object FlagQualifiers {
    const val BOOTSTRAP_SCOPED_FLAGS: String = "bootstrapScopedFlags"
    const val BACKEND_SCOPED_FLAGS: String = "backendScopedFlags"
    const val FLAG_ACCESS_ERROR_LINK: String = "flagAccessErrorLink"
    const val ENV_BOOTSTRAP_PROVIDER: String = "envBootstrapFlagProvider"
    const val CLIENT_UNLEASH_SDK_CLIENT: String = "clientUnleashSdkClient"
    const val SERVER_UNLEASH_SDK_CLIENT: String = "serverUnleashSdkClient"
    const val CLIENT_REMOTE_FLAG_PROVIDER: String = "clientRemoteFlagProvider"
    const val SERVER_REMOTE_FLAG_PROVIDER: String = "serverRemoteFlagProvider"
    const val GROWTHBOOK_FLAG_PROVIDER: String = "growthBookFlagProvider"
    const val MOBILE_FLAG_CHAIN: String = "mobileFlagChain"
    const val BACKEND_FLAG_CHAIN: String = "backendFlagChain"
}

/**
 * Convenience bridge from backend [AppEnvironment] to core [FlagEnvironmentKeyMapper].
 */
fun FlagEnvironmentKeyMapper.toFlagEnvironment(appEnvironment: AppEnvironment): FlagEnvironment = toFlagEnvironment(appEnvironment.value)

/**
 * Pure configuration overrides extracted from [ConfigSource] to initialize
 * `DefaultFlagEnvironmentKeyMapper` in `di/SharedCoreModule.kt`.
 */
data class EnvironmentMapperOverrides(
    val customAliases: Map<String, FlagEnvironment>,
    val customKeysByEnvironment: Map<FlagEnvironment, String>,
)

/**
 * Reads optional `flags.env.alias.*` / `FLAGS_ENV_ALIAS_*` and `flags.env.key.*` / `FLAGS_ENV_KEY_*`
 * overrides from [configSource].
 */
fun loadEnvironmentMapperOverrides(
    configSource: ConfigSource,
    parseEnvironment: (String?) -> FlagEnvironment?,
): EnvironmentMapperOverrides {
    val aliasOverrides = linkedMapOf<String, FlagEnvironment>()
    configSource.getAllWithPrefix("flags.env.alias.", "FLAGS_ENV_ALIAS_").forEach { (alias, rawTarget) ->
        val target = parseEnvironment(rawTarget)
        if (target != null) {
            aliasOverrides[alias] = target
        }
    }

    val keyOverrides = linkedMapOf<FlagEnvironment, String>()
    FlagEnvironment.entries.forEach { env ->
        val lower = env.name.lowercase()
        val overrideKey = configSource.get("flags.env.key.$lower", "FLAGS_ENV_KEY_${env.name}")
        if (!overrideKey.isNullOrBlank()) {
            keyOverrides[env] = overrideKey.trim()
        }
    }

    return EnvironmentMapperOverrides(
        customAliases = aliasOverrides,
        customKeysByEnvironment = keyOverrides,
    )
}
