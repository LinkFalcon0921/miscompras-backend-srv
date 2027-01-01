package com.miscompras.backend.flags.cache

import com.miscompras.backend.contracts.config.FlagResilienceCache
import com.miscompras.core.models.FlagPlatform
import com.miscompras.core.models.FlagSnapshot
import com.miscompras.core.models.FlagValue
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap

/**
 * Non-blocking, bounded in-memory [FlagResilienceCache] acting as a last-resort
 * resilience cushion when all providers and `.env` fail/miss.
 *
 * Enforces the pre-expiry revalidation rule: if [minRemainingCooldownMs] is positive
 * and `<= preExpiryRevalidateMs`, cached entries are bypassed so upstream providers
 * are re-probed before their retry window closes.
 */
class DefaultFlagResilienceCache(
    private val ttlMs: Long,
    private val maxEntries: Int,
    private val preExpiryRevalidateMs: Long,
) : FlagResilienceCache {
    private data class ValueCacheKey(
        val platform: FlagPlatform,
        val key: String,
        val contextKey: String,
    )

    private data class SnapshotCacheKey(
        val platform: FlagPlatform,
        val contextKey: String,
    )

    private data class CachedItem<T>(
        val value: T,
        val expiresAtMs: Long,
    )

    private val valueCache = ConcurrentHashMap<ValueCacheKey, CachedItem<FlagValue>>()
    private val snapshotCache = ConcurrentHashMap<SnapshotCacheKey, CachedItem<FlagSnapshot>>()

    override fun getIfValid(
        platform: FlagPlatform,
        key: String,
        contextKey: String,
        minRemainingCooldownMs: Long,
        nowMs: Long,
    ): FlagValue? {
        if (shouldBypassForRevalidation(minRemainingCooldownMs)) {
            logger.debug(
                "Bypassing resilience cache for pre-expiry revalidation: platform={} key={} remainingCooldownMs={}",
                platform.name.lowercase(),
                key,
                minRemainingCooldownMs,
            )
            return null
        }
        val ck = ValueCacheKey(platform, key, contextKey)
        val item = valueCache[ck] ?: return null
        if (item.expiresAtMs <= nowMs) {
            valueCache.remove(ck, item)
            return null
        }
        return item.value
    }

    override fun put(
        platform: FlagPlatform,
        key: String,
        contextKey: String,
        value: FlagValue,
        nowMs: Long,
    ) {
        evictIfNeeded(valueCache, nowMs)
        valueCache[ValueCacheKey(platform, key, contextKey)] = CachedItem(value, nowMs + ttlMs)
    }

    override fun getSnapshotIfValid(
        platform: FlagPlatform,
        contextKey: String,
        minRemainingCooldownMs: Long,
        nowMs: Long,
    ): FlagSnapshot? {
        if (shouldBypassForRevalidation(minRemainingCooldownMs)) {
            logger.debug(
                "Bypassing resilience snapshot cache for pre-expiry revalidation: platform={} remainingCooldownMs={}",
                platform.name.lowercase(),
                minRemainingCooldownMs,
            )
            return null
        }
        val ck = SnapshotCacheKey(platform, contextKey)
        val item = snapshotCache[ck] ?: return null
        if (item.expiresAtMs <= nowMs) {
            snapshotCache.remove(ck, item)
            return null
        }
        return item.value
    }

    override fun putSnapshot(
        platform: FlagPlatform,
        contextKey: String,
        snapshot: FlagSnapshot,
        nowMs: Long,
    ) {
        evictIfNeeded(snapshotCache, nowMs)
        snapshotCache[SnapshotCacheKey(platform, contextKey)] = CachedItem(snapshot, nowMs + ttlMs)
    }

    override fun close() {
        valueCache.clear()
        snapshotCache.clear()
    }

    private fun shouldBypassForRevalidation(minRemainingCooldownMs: Long): Boolean =
        minRemainingCooldownMs > 0L && minRemainingCooldownMs <= preExpiryRevalidateMs

    private fun <K, V> evictIfNeeded(
        map: ConcurrentHashMap<K, CachedItem<V>>,
        nowMs: Long,
    ) {
        if (map.size < maxEntries) return
        map.entries.removeIf { it.value.expiresAtMs <= nowMs }
        if (map.size >= maxEntries) {
            var toRemove = map.size - maxEntries + 1
            for (k in map.keys) {
                if (toRemove <= 0) break
                if (map.remove(k) != null) toRemove--
            }
        }
    }

    companion object {
        private val logger = LoggerFactory.getLogger(DefaultFlagResilienceCache::class.java)
    }
}
