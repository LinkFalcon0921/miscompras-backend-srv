package com.miscompras.backend.flags

import com.miscompras.backend.contracts.config.AppEnvironment
import com.miscompras.backend.contracts.config.ConfigSource
import com.miscompras.core.models.FlagEnvironment

/**
 * Port translating runtime environment names/aliases into canonical [FlagEnvironment] values
 * (`DEV`, `STAGING`, `PROD`) and back to configurable provider environment keys.
 */
interface EnvEnvironmentKeyMapper {
    /**
     * Translates a raw environment label (e.g., `"development"`, `"qa"`, `"production"`) into a
     * canonical [FlagEnvironment], falling back to [FlagEnvironment.DEV] for unknown/test aliases.
     */
    fun toFlagEnvironment(rawEnvironment: String?): FlagEnvironment

    /** Translates the BFF [AppEnvironment] into a canonical [FlagEnvironment]. */
    fun toFlagEnvironment(appEnvironment: AppEnvironment): FlagEnvironment

    /** Returns the configured external/provider key alias for [environment]. */
    fun toEnvironmentKey(environment: FlagEnvironment): String
}

/**
 * Configurable [EnvEnvironmentKeyMapper] backed by [ConfigSource] overrides and safe defaults.
 *
 * Keeps `FlagEnvironment` strictly `{DEV, STAGING, PROD}` while allowing per-deployment or test
 * aliases via `flags.env.alias.<alias>=DEV|STAGING|PROD` (`FLAGS_ENV_ALIAS_<ALIAS>`) and
 * `flags.env.key.<dev|staging|prod>=<key>` (`FLAGS_ENV_KEY_<DEV|STAGING|PROD>`).
 */
class DefaultEnvEnvironmentKeyMapper(
    customAliases: Map<String, FlagEnvironment> = emptyMap(),
    customKeysByEnvironment: Map<FlagEnvironment, String> = emptyMap(),
) : EnvEnvironmentKeyMapper {
    private val normalizedAliases: Map<String, FlagEnvironment> =
        buildMap {
            putAll(DEFAULT_ALIASES)
            customAliases.forEach { (alias, target) ->
                val normalized = alias.trim().lowercase()
                if (normalized.isNotEmpty()) {
                    put(normalized, target)
                }
            }
        }

    private val keysByEnvironment: Map<FlagEnvironment, String> =
        buildMap {
            putAll(DEFAULT_KEYS)
            customKeysByEnvironment.forEach { (env, key) ->
                val trimmed = key.trim()
                if (trimmed.isNotEmpty()) {
                    put(env, trimmed)
                }
            }
        }

    override fun toFlagEnvironment(rawEnvironment: String?): FlagEnvironment {
        val normalized = rawEnvironment?.trim()?.lowercase().orEmpty()
        if (normalized.isEmpty()) return FlagEnvironment.DEV
        return normalizedAliases[normalized] ?: FlagEnvironment.DEV
    }

    override fun toFlagEnvironment(appEnvironment: AppEnvironment): FlagEnvironment = toFlagEnvironment(appEnvironment.value)

    override fun toEnvironmentKey(environment: FlagEnvironment): String =
        keysByEnvironment[environment] ?: DEFAULT_KEYS.getValue(environment)

    companion object {
        private val DEFAULT_ALIASES: Map<String, FlagEnvironment> =
            mapOf(
                "dev" to FlagEnvironment.DEV,
                "development" to FlagEnvironment.DEV,
                "local" to FlagEnvironment.DEV,
                "qa" to FlagEnvironment.DEV,
                "test" to FlagEnvironment.DEV,
                "staging" to FlagEnvironment.STAGING,
                "stage" to FlagEnvironment.STAGING,
                "preprod" to FlagEnvironment.STAGING,
                "prod" to FlagEnvironment.PROD,
                "production" to FlagEnvironment.PROD,
            )

        private val DEFAULT_KEYS: Map<FlagEnvironment, String> =
            mapOf(
                FlagEnvironment.DEV to "dev",
                FlagEnvironment.STAGING to "staging",
                FlagEnvironment.PROD to "prod",
            )

        /**
         * Builds a [DefaultEnvEnvironmentKeyMapper] loading optional alias/key overrides from [configSource].
         */
        fun fromConfigSource(configSource: ConfigSource): DefaultEnvEnvironmentKeyMapper {
            val aliasOverrides = linkedMapOf<String, FlagEnvironment>()
            configSource.getAllWithPrefix("flags.env.alias.", "FLAGS_ENV_ALIAS_").forEach { (alias, rawTarget) ->
                val target = parseFlagEnvironmentOrNull(rawTarget)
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
                    aliasOverrides.putIfAbsent(overrideKey.trim().lowercase(), env)
                }
            }

            return DefaultEnvEnvironmentKeyMapper(
                customAliases = aliasOverrides,
                customKeysByEnvironment = keyOverrides,
            )
        }

        private fun parseFlagEnvironmentOrNull(raw: String): FlagEnvironment? =
            when (raw.trim().uppercase()) {
                "DEV", "DEVELOPMENT" -> FlagEnvironment.DEV
                "STAGING", "STAGE" -> FlagEnvironment.STAGING
                "PROD", "PRODUCTION" -> FlagEnvironment.PROD
                else -> null
            }
    }
}
