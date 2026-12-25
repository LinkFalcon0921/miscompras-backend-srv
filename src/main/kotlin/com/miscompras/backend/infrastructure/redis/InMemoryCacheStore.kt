package com.miscompras.backend.infrastructure.redis

import com.miscompras.backend.contracts.cache.CacheStore
import com.miscompras.backend.contracts.common.ClockProvider
import com.miscompras.backend.contracts.health.ComponentHealth
import com.miscompras.backend.contracts.health.HealthStatus
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration

/**
 * Thread-safe in-memory [CacheStore] using [ClockProvider] for deterministic TTL expiration
 * when `REDIS_ENABLED=false`.
 */
class InMemoryCacheStore(
    private val clockProvider: ClockProvider,
    private val maxEntries: Int = 10_000,
) : CacheStore {
    private data class Entry(
        val value: String,
        val expiresAtEpochMs: Long,
    )

    private val entries = ConcurrentHashMap<String, Entry>()

    override val componentName: String = "in-memory-cache"

    override suspend fun get(key: String): String? {
        val now = clockProvider.nowEpochMillis()
        val entry = entries[key] ?: return null
        if (entry.expiresAtEpochMs <= now) {
            entries.remove(key, entry)
            return null
        }
        return entry.value
    }

    override suspend fun set(
        key: String,
        value: String,
        ttl: Duration,
    ) {
        val now = clockProvider.nowEpochMillis()
        val expiresAt = now + ttl.inWholeMilliseconds.coerceAtLeast(1L)
        if (entries.size >= maxEntries && !entries.containsKey(key)) {
            evictExpired(now)
            if (entries.size >= maxEntries) {
                entries.keys.firstOrNull()?.let { entries.remove(it) }
            }
        }
        entries[key] = Entry(value = value, expiresAtEpochMs = expiresAt)
    }

    override suspend fun delete(key: String): Boolean = entries.remove(key) != null

    override suspend fun ping(): Boolean = true

    override suspend fun checkHealth(): ComponentHealth =
        ComponentHealth(
            component = componentName,
            status = HealthStatus.Healthy,
            latencyMs = 0L,
        )

    override fun close() {
        entries.clear()
    }

    private fun evictExpired(nowEpochMs: Long) {
        entries.entries.removeIf { (_, entry) -> entry.expiresAtEpochMs <= nowEpochMs }
    }
}
