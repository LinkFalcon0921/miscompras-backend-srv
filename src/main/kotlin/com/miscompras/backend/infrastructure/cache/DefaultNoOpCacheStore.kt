package com.miscompras.backend.infrastructure.cache

import com.miscompras.backend.contracts.cache.CacheStore
import com.miscompras.backend.contracts.health.ComponentHealth
import com.miscompras.backend.contracts.health.HealthStatus
import kotlin.time.Duration

/**
 * Safe no-op [CacheStore] activated when `BackendFeatureFlag.CACHE_ENABLED` is disabled
 * or when operating in minimal local mode without Redis.
 */
class DefaultNoOpCacheStore : CacheStore {
    override val componentName: String = "cache-noop"

    override suspend fun get(key: String): String? = null

    override suspend fun set(
        key: String,
        value: String,
        ttl: Duration,
    ) = Unit

    override suspend fun delete(key: String): Boolean = false

    override suspend fun ping(): Boolean = true

    override suspend fun checkHealth(): ComponentHealth = ComponentHealth(componentName, HealthStatus.Healthy, latencyMs = 0L)

    override fun close() = Unit
}
