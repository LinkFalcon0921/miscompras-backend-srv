package com.miscompras.backend.flags.remote

import com.miscompras.core.contracts.flags.FlagEnvironmentKeyMapper
import com.miscompras.core.contracts.flags.FlagProviderLink
import com.miscompras.core.models.FlagEntry
import com.miscompras.core.models.FlagEvaluationContext
import com.miscompras.core.models.FlagSnapshot
import com.miscompras.core.models.FlagValue

/**
 * [FlagProviderLink] (`sourceName = "unleash"`) delegating snapshot fetches to [RemoteFlagClient]
 * and optionally populating a downstream cache via [onSnapshotFetched].
 *
 * Errors thrown by [RemoteFlagClient] propagate as typed `FlagAccessException`:
 * - `Offline` / `Timeout` / `ProviderUnavailable` fall through to the next link in `FlagProviderLink.link(...)`.
 * - `Unauthorized` / `Ineligible` short-circuit immediately.
 */
class UnleashFlagProviderLink(
    private val remoteClient: RemoteFlagClient,
    private val environmentKeyMapper: FlagEnvironmentKeyMapper,
    private val onSnapshotFetched: ((FlagEvaluationContext, FlagSnapshot) -> Unit)? = null,
) : FlagProviderLink {
    override val sourceName: String = DefaultUnleashHttpFlagClient.SOURCE_NAME

    override fun evaluate(
        key: String,
        context: FlagEvaluationContext,
    ): FlagValue? {
        val snapshot = evaluateSnapshot(context)
        val normalizedKey = key.trim().lowercase()
        return (snapshot.flags[normalizedKey] as? FlagEntry.Resolved)?.data
    }

    override fun evaluateSnapshot(context: FlagEvaluationContext): FlagSnapshot {
        val environmentKey = environmentKeyMapper.toEnvironmentKey(context.environment)
        val snapshot = remoteClient.fetchSnapshot(context, environmentKey)
        onSnapshotFetched?.invoke(context, snapshot)
        return snapshot
    }
}
