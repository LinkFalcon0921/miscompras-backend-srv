package com.miscompras.backend.infrastructure.cache

import kotlin.time.Duration

/**
 * Port for distributed key-value cache operations backed by Redis.
 */
interface CacheStore : AutoCloseable {
    suspend fun get(key: String): String?

    suspend fun set(
        key: String,
        value: String,
        ttl: Duration,
    )

    suspend fun delete(key: String): Boolean

    suspend fun ping(): Boolean
}
