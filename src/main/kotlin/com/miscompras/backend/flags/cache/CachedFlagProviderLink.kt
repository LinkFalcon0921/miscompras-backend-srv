package com.miscompras.backend.flags.cache

import com.miscompras.backend.contracts.cache.CacheStore
import com.miscompras.core.contracts.flags.FlagProviderLink
import com.miscompras.core.models.CoreJson
import com.miscompras.core.models.FlagEntry
import com.miscompras.core.models.FlagEvaluationContext
import com.miscompras.core.models.FlagSnapshot
import com.miscompras.core.models.FlagValue
import kotlinx.coroutines.runBlocking
import org.slf4j.LoggerFactory
import kotlin.time.Duration.Companion.seconds

/**
 * Server-only [FlagProviderLink] (`sourceName = "cache"`) backed by [CacheStore] (Valkey or
 * InMemory) providing resilient fallback snapshots when the remote provider is offline or times out.
 */
class CachedFlagProviderLink(
    private val cacheStore: CacheStore,
    private val ttlSeconds: Long,
) : FlagProviderLink {
    override val sourceName: String = SOURCE_NAME

    init {
        require(ttlSeconds > 0L) { "CachedFlagProviderLink.ttlSeconds must be > 0, got $ttlSeconds." }
    }

    /**
     * Persists a fresh [snapshot] under the platform/environment cache key. Failures are logged at
     * DEBUG without interrupting the caller's flag evaluation.
     */
    fun store(
        context: FlagEvaluationContext,
        snapshot: FlagSnapshot,
    ) {
        val key = cacheKey(context)
        runCatching {
            val encoded = CoreJson.encodeToString(snapshot.copy(source = SOURCE_NAME))
            runBlocking {
                cacheStore.set(key, encoded, ttlSeconds.seconds)
            }
        }.onFailure { ex ->
            logger.debug("Failed to cache FlagSnapshot [key={}, reason={}]", key, ex.javaClass.simpleName)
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
        return runCatching {
            val raw = runBlocking { cacheStore.get(key) } ?: return null
            CoreJson.decodeFromString<FlagSnapshot>(raw)
        }.onFailure { ex ->
            logger.debug("Cache miss/decode error for FlagSnapshot [key={}, reason={}]", key, ex.javaClass.simpleName)
        }.getOrNull()
    }

    private fun cacheKey(context: FlagEvaluationContext): String =
        "$KEY_PREFIX:${context.platform.name.lowercase()}:${context.environment.name.lowercase()}"

    companion object {
        const val SOURCE_NAME: String = "cache"
        private const val KEY_PREFIX: String = "flags:snapshot"
        private val logger = LoggerFactory.getLogger(CachedFlagProviderLink::class.java)
    }
}
