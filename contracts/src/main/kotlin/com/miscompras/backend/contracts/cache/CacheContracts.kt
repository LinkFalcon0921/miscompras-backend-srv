package com.miscompras.backend.contracts.cache

import com.miscompras.backend.contracts.health.HealthCheckable
import kotlin.time.Duration

/**
 * Policy options for writing entries into a [CacheStore].
 */
data class CacheEntryOptions(
    val ttl: Duration,
    val overwriteExisting: Boolean = true,
) {
    init {
        require(ttl.isPositive()) {
            "CacheEntryOptions ttl must be positive, got $ttl."
        }
    }
}

/**
 * Vendor-agnostic key-value cache port (Redis, Valkey, in-memory, etc.).
 */
interface CacheStore :
    AutoCloseable,
    HealthCheckable {
    suspend fun get(key: String): String?

    suspend fun set(
        key: String,
        value: String,
        ttl: Duration,
    )

    suspend fun set(
        key: String,
        value: String,
        options: CacheEntryOptions,
    ) {
        set(key = key, value = value, ttl = options.ttl)
    }

    suspend fun delete(key: String): Boolean

    suspend fun ping(): Boolean
}
