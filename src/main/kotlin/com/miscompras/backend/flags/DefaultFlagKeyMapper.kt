package com.miscompras.backend.flags

import com.miscompras.backend.contracts.config.FeatureFlagKeys
import com.miscompras.backend.contracts.config.FlagKeyMapper
import com.miscompras.core.models.FlagPlatform

/**
 * Default [FlagKeyMapper] separating `MOBILE` (`snake_case` / `FEATURE_*`) and
 * `BACKEND` (dot-separated / `SERVER_FEATURE_*`) keys without `feature.` noise
 * in remote providers.
 */
class DefaultFlagKeyMapper : FlagKeyMapper {
    override fun toProviderKey(
        rawKey: String,
        platform: FlagPlatform,
    ): String {
        val trimmed = rawKey.trim()
        if (trimmed.isEmpty()) return ""
        return when (platform) {
            FlagPlatform.MOBILE ->
                trimmed
                    .uppercase()
                    .removePrefix("FEATURE_")
                    .removePrefix("FEATURE.")
                    .replace('.', '_')
            FlagPlatform.BACKEND -> trimmed.lowercase().removePrefix("feature.")
        }
    }

    override fun toEnvKey(
        rawKey: String,
        platform: FlagPlatform,
    ): String {
        val normalized =
            toProviderKey(rawKey, platform)
                .replace('.', '_')
                .replace('-', '_')
                .uppercase()
        return when (platform) {
            FlagPlatform.MOBILE -> "$MOBILE_ENV_PREFIX$normalized"
            FlagPlatform.BACKEND -> "$BACKEND_ENV_PREFIX$normalized"
        }
    }

    override fun fromEnvKey(
        envKey: String,
        platform: FlagPlatform,
    ): String? {
        val upper = envKey.trim().uppercase()
        return when (platform) {
            FlagPlatform.MOBILE ->
                upper
                    .takeIf { it.startsWith(MOBILE_ENV_PREFIX) }
                    ?.removePrefix(MOBILE_ENV_PREFIX)
                    ?.lowercase()
                    ?.takeIf { it.isNotEmpty() }
            FlagPlatform.BACKEND ->
                upper
                    .takeIf { it.startsWith(BACKEND_ENV_PREFIX) }
                    ?.removePrefix(BACKEND_ENV_PREFIX)
                    ?.lowercase()
                    ?.replace('_', '.')
                    ?.takeIf { it.isNotEmpty() }
        }
    }

    override fun canonicalKeyFor(
        flag: FeatureFlagKeys,
        platform: FlagPlatform,
    ): String =
        when (platform) {
            FlagPlatform.MOBILE -> flag.name
            FlagPlatform.BACKEND -> flag.propertyKey.lowercase()
        }

    companion object {
        const val MOBILE_ENV_PREFIX: String = "FEATURE_"
        const val BACKEND_ENV_PREFIX: String = "SERVER_FEATURE_"
    }
}
