package com.miscompras.backend.flags.cache

import com.miscompras.backend.contracts.cache.CacheKeyBuilder
import com.miscompras.backend.contracts.cache.CacheStore
import com.miscompras.backend.contracts.common.ClockProvider
import com.miscompras.core.contracts.flags.FlagProviderLink
import com.miscompras.core.models.CoreJson
import com.miscompras.core.models.FlagEntry
import com.miscompras.core.models.FlagEvaluationContext
import com.miscompras.core.models.FlagSnapshot
import com.miscompras.core.models.FlagValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.seconds

/**
 * Non-blocking L1 + async write-behind L2 [FlagProviderLink] (`sourceName = "cache"`) and
 * [FlagSnapshotCache].
 *
 * - Hot-path reads ([evaluate], [evaluateSnapshot]) perform O(1) lock-free lookups against an
 *   in-memory [ConcurrentHashMap] with deterministic TTL expiry via [ClockProvider] — **never**
 *   calling `runBlocking` on Ktor CIO event-loop threads.
 * - [store] updates L1 immediately and schedules an asynchronous write-behind `SET` to [CacheStore]
 *   on a bounded [CoroutineScope] only when the snapshot `revision` changed (or the previous entry
 *   was absent/expired/unpersisted).
 * - [warmUp] hydrates L1 asynchronously from [CacheStore] on startup so restarts survive an
 *   upstream Unleash outage without blocking startup or request threads.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DefaultCachedFlagProviderLink(
    private val cacheStore: CacheStore,
    private val cacheKeyBuilder: CacheKeyBuilder,
    private val clockProvider: ClockProvider,
    private val ttlSeconds: Long,
    writeBehindDispatcher: CoroutineDispatcher =
        Dispatchers.IO.limitedParallelism(DEFAULT_WRITE_BEHIND_PARALLELISM),
) : FlagProviderLink,
    FlagSnapshotCache {
    override val sourceName: String = SOURCE_NAME

    private data class L1Entry(
        val snapshot: FlagSnapshot,
        val expiresAtEpochMs: Long,
        val persistedRevision: String?,
    )

    private val l1Cache = ConcurrentHashMap<String, L1Entry>()
    private val supervisorJob = SupervisorJob()
    private val writeBehindScope = CoroutineScope(supervisorJob + writeBehindDispatcher)
    private val closed = AtomicBoolean(false)

    init {
        require(ttlSeconds > 0L) { "DefaultCachedFlagProviderLink.ttlSeconds must be > 0, got $ttlSeconds." }
    }

    override fun store(
        context: FlagEvaluationContext,
        snapshot: FlagSnapshot,
    ) {
        val key = cacheKey(context)
        val now = clockProvider.nowEpochMillis()
        val expiresAt = now + (ttlSeconds * MILLIS_PER_SECOND)
        val cachedSnapshot = snapshot.copy(source = SOURCE_NAME)
        var shouldPersist = false

        l1Cache.compute(key) { _, existing ->
            val activeExisting = existing?.takeIf { it.expiresAtEpochMs > now }
            shouldPersist = activeExisting == null || activeExisting.persistedRevision != cachedSnapshot.revision
            L1Entry(
                snapshot = cachedSnapshot,
                expiresAtEpochMs = expiresAt,
                persistedRevision =
                    if (shouldPersist) {
                        cachedSnapshot.revision
                    } else {
                        activeExisting?.persistedRevision
                    },
            )
        }

        if (!shouldPersist || closed.get()) return

        writeBehindScope.launch {
            try {
                val encoded = CoreJson.encodeToString(cachedSnapshot)
                cacheStore.set(key, encoded, ttlSeconds.seconds)
            } catch (ex: CancellationException) {
                throw ex
            } catch (ex: Exception) {
                logger.debug("Write-behind cache store failed [key={}, reason={}]", key, ex.javaClass.simpleName)
                // Clear persistedRevision marker so a subsequent store with the same revision retries L2 write.
                l1Cache.computeIfPresent(key) { _, current ->
                    if (current.snapshot.revision == cachedSnapshot.revision) {
                        current.copy(persistedRevision = null)
                    } else {
                        current
                    }
                }
            }
        }
    }

    override fun warmUp(contexts: Collection<FlagEvaluationContext>) {
        if (closed.get() || contexts.isEmpty()) return
        contexts.forEach { context ->
            val key = cacheKey(context)
            writeBehindScope.launch {
                try {
                    val raw = cacheStore.get(key) ?: return@launch
                    val decoded = CoreJson.decodeFromString<FlagSnapshot>(raw).copy(source = SOURCE_NAME)
                    val now = clockProvider.nowEpochMillis()
                    val expiresAt = now + (ttlSeconds * MILLIS_PER_SECOND)
                    l1Cache.compute(key) { _, existing ->
                        if (existing != null && existing.expiresAtEpochMs > now) {
                            existing
                        } else {
                            L1Entry(
                                snapshot = decoded,
                                expiresAtEpochMs = expiresAt,
                                persistedRevision = decoded.revision,
                            )
                        }
                    }
                } catch (ex: CancellationException) {
                    throw ex
                } catch (ex: Exception) {
                    logger.debug("Flag cache warm-up skipped [key={}, reason={}]", key, ex.javaClass.simpleName)
                }
            }
        }
    }

    override fun evaluate(
        key: String,
        context: FlagEvaluationContext,
    ): FlagValue? {
        val snapshot = evaluateSnapshot(context) ?: return null
        val normalizedKey = key.trim().lowercase()
        return (snapshot.flags[normalizedKey] as? FlagEntry.Resolved)?.data
    }

    override fun evaluateSnapshot(context: FlagEvaluationContext): FlagSnapshot? {
        val key = cacheKey(context)
        val now = clockProvider.nowEpochMillis()
        val entry = l1Cache[key] ?: return null
        if (entry.expiresAtEpochMs <= now) {
            l1Cache.remove(key, entry)
            return null
        }
        return entry.snapshot
    }

    override suspend fun flushAndClose() {
        if (closed.compareAndSet(false, true)) {
            withTimeoutOrNull(FLUSH_TIMEOUT_MS) {
                supervisorJob.children.toList().forEach { child: Job ->
                    child.join()
                }
            }
            writeBehindScope.cancel("DefaultCachedFlagProviderLink shutting down.")
        }
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            writeBehindScope.cancel("DefaultCachedFlagProviderLink closed.")
        }
    }

    private fun cacheKey(context: FlagEvaluationContext): String =
        cacheKeyBuilder.flagSnapshotKey(
            platform = context.platform.name,
            environment = context.environment.name,
        )

    companion object {
        const val SOURCE_NAME: String = "cache"
        private const val MILLIS_PER_SECOND: Long = 1_000L
        private const val DEFAULT_WRITE_BEHIND_PARALLELISM: Int = 2
        private const val FLUSH_TIMEOUT_MS: Long = 2_000L
        private val logger = LoggerFactory.getLogger(DefaultCachedFlagProviderLink::class.java)
    }
}
