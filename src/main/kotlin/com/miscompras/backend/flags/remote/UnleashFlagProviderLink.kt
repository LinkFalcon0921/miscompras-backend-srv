package com.miscompras.backend.flags.remote

import com.miscompras.backend.flags.EnvBootstrapFlagProviderLink
import com.miscompras.backend.flags.unleash.DefaultUnleashSdkClient
import com.miscompras.backend.flags.unleash.UnleashSdkClient
import com.miscompras.core.contracts.flags.FlagEnvironmentKeyMapper
import com.miscompras.core.contracts.flags.FlagProviderLink
import com.miscompras.core.models.FlagEntry
import com.miscompras.core.models.FlagEvaluationContext
import com.miscompras.core.models.FlagPlatform
import com.miscompras.core.models.FlagSnapshot
import com.miscompras.core.models.FlagValue

/**
 * [FlagProviderLink] (`sourceName = "unleash"`) backed by the official Unleash JVM SDK via
 * [UnleashSdkClient], evaluating exact flat keys (`BackendFeatureFlag.wireKey`) and filtering
 * [FlagPlatform.MOBILE] snapshots through [EnvBootstrapFlagProviderLink.PUBLIC_BOOTSTRAP_ALLOWLIST].
 *
 * Errors thrown by [UnleashSdkClient] propagate as typed `FlagAccessException`:
 * - `Offline` / `Timeout` / `ProviderUnavailable` fall through to the next link in `FlagProviderLink.link(...)`.
 * - `Unauthorized` / `Ineligible` short-circuit immediately.
 */
class UnleashFlagProviderLink(
    private val unleashClient: UnleashSdkClient,
    private val environmentKeyMapper: FlagEnvironmentKeyMapper,
    private val extraPublicKeys: Set<String> = emptySet(),
    private val onSnapshotFetched: ((FlagEvaluationContext, FlagSnapshot) -> Unit)? = null,
) : FlagProviderLink {
    override val sourceName: String = DefaultUnleashSdkClient.SOURCE_NAME

    private val publicAllowlist: Set<String> =
        EnvBootstrapFlagProviderLink.PUBLIC_BOOTSTRAP_ALLOWLIST +
            extraPublicKeys
                .map { it.trim().lowercase() }
                .filter { it.isNotEmpty() && !EnvBootstrapFlagProviderLink.isProhibitedKey(it) }

    override fun evaluate(
        key: String,
        context: FlagEvaluationContext,
    ): FlagValue? {
        val normalizedKey = key.trim().lowercase()
        if (normalizedKey.isEmpty() || EnvBootstrapFlagProviderLink.isProhibitedKey(normalizedKey)) {
            return null
        }
        if (context.platform == FlagPlatform.MOBILE && normalizedKey !in publicAllowlist) {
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
            val normalizedKey = rawName.trim().lowercase()
            if (normalizedKey.isEmpty() || EnvBootstrapFlagProviderLink.isProhibitedKey(normalizedKey)) {
                continue
            }
            if (context.platform == FlagPlatform.MOBILE && normalizedKey !in publicAllowlist) {
                continue
            }
            val entry = unleashClient.evaluateToggle(normalizedKey, context, environmentKey) ?: continue
            entries[normalizedKey] = entry
        }

        val sorted = entries.toSortedMap()
        val snapshot =
            FlagSnapshot(
                environment = context.environment,
                platform = context.platform,
                revision = EnvBootstrapFlagProviderLink.computeDeterministicRevision(sorted, prefix = sourceName),
                flags = sorted,
                source = sourceName,
            )
        onSnapshotFetched?.invoke(context, snapshot)
        return snapshot
    }
}
