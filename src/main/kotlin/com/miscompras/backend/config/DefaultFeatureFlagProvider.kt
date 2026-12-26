package com.miscompras.backend.config

import com.miscompras.backend.contracts.config.BackendFeatureFlag
import com.miscompras.backend.contracts.config.FeatureFlagProvider
import com.miscompras.core.contracts.flags.FeatureFlagEvaluator
import com.miscompras.core.models.FlagEntry
import com.miscompras.core.models.FlagEnvironment
import com.miscompras.core.models.FlagEvaluationContext
import com.miscompras.core.models.FlagPlatform
import com.miscompras.core.models.FlagValue

/**
 * Legacy [FeatureFlagProvider] adapter retained for `0.6.x` compatibility during the `0.7.x`
 * migration window.
 *
 * Scheduled for removal in `0.8.x` / `0.9.x` once all BFF consumers migrate directly to
 * [FeatureFlagEvaluator] / `ScopedFlagManager` backed by `EnvBootstrapFlagProviderLink` (`core:0.7.0`).
 */
@Deprecated(
    message =
        "Replaced by FeatureFlagEvaluator / ScopedFlagManager backed by EnvBootstrapFlagProviderLink " +
            "(com.miscompras.core:0.7.0). Scheduled for removal in 0.8.x/0.9.x.",
)
class DefaultFeatureFlagProvider private constructor(
    private val resolvedFlags: Map<String, Boolean>,
    private val evaluator: FeatureFlagEvaluator?,
    private val backendContext: FlagEvaluationContext?,
) : FeatureFlagProvider {
    constructor(resolvedFlags: Map<String, Boolean>) : this(
        resolvedFlags = resolvedFlags,
        evaluator = null,
        backendContext = null,
    )

    constructor(
        evaluator: FeatureFlagEvaluator,
        environment: FlagEnvironment,
    ) : this(
        resolvedFlags = emptyMap(),
        evaluator = evaluator,
        backendContext =
            FlagEvaluationContext(
                platform = FlagPlatform.BACKEND,
                environment = environment,
            ),
    )

    override fun isEnabled(flag: BackendFeatureFlag): Boolean {
        if (evaluator != null && backendContext != null) {
            return evaluator.evaluateBoolean(flag.wireKey, backendContext, flag.defaultEnabled)
        }
        return resolvedFlags[flag.wireKey] ?: flag.defaultEnabled
    }

    override fun isEnabled(
        flagKey: String,
        default: Boolean,
    ): Boolean {
        val normalized = flagKey.trim().lowercase()
        if (evaluator != null && backendContext != null) {
            return evaluator.evaluateBoolean(normalized, backendContext, default)
        }
        return resolvedFlags[normalized] ?: default
    }

    override fun snapshot(): Map<String, Boolean> {
        if (evaluator != null && backendContext != null) {
            val snap = evaluator.evaluateSnapshot(backendContext)
            return buildMap {
                BackendFeatureFlag.entries.forEach { flag ->
                    val resolved = (snap.flags[flag.wireKey] as? FlagEntry.Resolved)?.data as? FlagValue.BooleanValue
                    put(flag.wireKey, resolved?.value ?: flag.defaultEnabled)
                }
                snap.flags.forEach { (key, entry) ->
                    val boolVal = (entry as? FlagEntry.Resolved)?.data as? FlagValue.BooleanValue
                    if (boolVal != null) {
                        put(key, boolVal.value)
                    }
                }
            }
        }
        return buildMap {
            BackendFeatureFlag.entries.forEach { flag ->
                put(flag.wireKey, resolvedFlags[flag.wireKey] ?: flag.defaultEnabled)
            }
            resolvedFlags.forEach { (key, value) ->
                put(key, value)
            }
        }
    }
}
