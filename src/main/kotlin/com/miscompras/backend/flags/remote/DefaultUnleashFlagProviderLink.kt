package com.miscompras.backend.flags.remote

import com.miscompras.backend.contracts.config.FlagKeyMapper
import com.miscompras.backend.flags.FlagRevisionHasher
import com.miscompras.backend.flags.FlagSafetyPolicy
import com.miscompras.backend.flags.unleash.UnleashSdkClient
import com.miscompras.core.contracts.flags.FlagEnvironmentKeyMapper
import com.miscompras.core.contracts.flags.FlagProviderLink
import com.miscompras.core.models.FlagEntry
import com.miscompras.core.models.FlagEvaluationContext
import com.miscompras.core.models.FlagPlatform
import com.miscompras.core.models.FlagSnapshot
import com.miscompras.core.models.FlagValue

/**
 * Default [FlagProviderLink] (`sourceName = "unleash"`) backed by the official Unleash JVM SDK via
 * [UnleashSdkClient], evaluating `MOBILE` (`snake_case`) and `BACKEND` (dot-separated) keys
 * without `feature.` noise and filtering [FlagPlatform.MOBILE] snapshots through [FlagSafetyPolicy].
 */
class DefaultUnleashFlagProviderLink(
    private val unleashClient: UnleashSdkClient,
    private val environmentKeyMapper: FlagEnvironmentKeyMapper,
    private val flagSafetyPolicy: FlagSafetyPolicy,
    private val revisionHasher: FlagRevisionHasher,
    private val flagKeyMapper: FlagKeyMapper,
    private val extraPublicKeys: Set<String> = emptySet(),
) : FlagProviderLink {
    override val sourceName: String = UnleashSdkClient.SOURCE_NAME

    private val publicAllowlist: Set<String> =
        flagSafetyPolicy.buildPublicAllowlist(extraPublicKeys)

    override fun evaluate(
        key: String,
        context: FlagEvaluationContext,
    ): FlagValue? {
        val normalizedKey = flagKeyMapper.toProviderKey(key, context.platform)
        if (normalizedKey.isEmpty() || flagSafetyPolicy.isProhibitedKey(normalizedKey)) {
            return null
        }
        if (context.platform == FlagPlatform.MOBILE && normalizedKey.lowercase() !in publicAllowlist) {
            return null
        }
        val environmentKey = environmentKeyMapper.toEnvironmentKey(context.environment)
        val entry = unleashClient.evaluateToggle(normalizedKey, context, environmentKey) ?: return null
        return (entry as? FlagEntry.Resolved)?.data
    }

    override fun evaluateSnapshot(context: FlagEvaluationContext): FlagSnapshot {
        val environmentKey = environmentKeyMapper.toEnvironmentKey(context.environment)
        val toggleNames = unleashClient.listToggleNames()
        val entries = linkedMapOf<String, FlagEntry>()

        for (rawName in toggleNames) {
            val normalizedKey = flagKeyMapper.toProviderKey(rawName, context.platform)
            if (normalizedKey.isEmpty() || flagSafetyPolicy.isProhibitedKey(normalizedKey)) {
                continue
            }
            if (context.platform == FlagPlatform.MOBILE && normalizedKey.lowercase() !in publicAllowlist) {
                continue
            }
            val entry = unleashClient.evaluateToggle(normalizedKey, context, environmentKey) ?: continue
            entries[normalizedKey] = entry
        }

        val sorted = entries.toSortedMap()
        return FlagSnapshot(
            environment = context.environment,
            platform = context.platform,
            revision = revisionHasher.computeDeterministicRevision(sorted, prefix = sourceName),
            flags = sorted,
            source = sourceName,
        )
    }
}
