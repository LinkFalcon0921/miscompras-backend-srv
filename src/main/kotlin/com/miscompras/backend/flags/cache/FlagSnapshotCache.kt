package com.miscompras.backend.flags.cache

import com.miscompras.core.models.FlagEvaluationContext
import com.miscompras.core.models.FlagSnapshot

/**
 * Segregated port for storing, warming up, and draining cached [FlagSnapshot] entries
 * independently of the synchronous [com.miscompras.core.contracts.flags.FlagProviderLink] read contract.
 */
interface FlagSnapshotCache : AutoCloseable {
    /** Updates the in-memory L1 cache immediately and schedules non-blocking write-behind persistence. */
    fun store(
        context: FlagEvaluationContext,
        snapshot: FlagSnapshot,
    )

    /** Schedules non-blocking background warm-up of L1 cache entries from durable storage on startup. */
    fun warmUp(contexts: Collection<FlagEvaluationContext>)

    /** Drains pending write-behind persistence operations within a bounded timeout and closes the scope. */
    suspend fun flushAndClose()
}
