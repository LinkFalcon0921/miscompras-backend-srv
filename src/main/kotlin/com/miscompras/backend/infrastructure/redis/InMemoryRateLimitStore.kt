package com.miscompras.backend.infrastructure.redis

import com.miscompras.backend.application.services.CacheKeyBuilder
import com.miscompras.backend.contracts.common.ClockProvider
import com.miscompras.backend.contracts.health.ComponentHealth
import com.miscompras.backend.contracts.health.HealthStatus
import com.miscompras.backend.contracts.security.DistributedRateLimitStore
import com.miscompras.backend.contracts.security.RateLimitDecision
import java.util.concurrent.ConcurrentHashMap

/**
 * Thread-safe in-memory [DistributedRateLimitStore] using [ConcurrentHashMap.compute]
 * and [ClockProvider] for deterministic fixed-window expiration when `REDIS_ENABLED=false`.
 */
class InMemoryRateLimitStore(
    private val keyBuilder: CacheKeyBuilder,
    private val clockProvider: ClockProvider,
) : DistributedRateLimitStore {
    private data class WindowCounter(
        val count: Long,
        val expiresAtEpochMs: Long,
    )

    private val counters = ConcurrentHashMap<String, WindowCounter>()

    override val componentName: String = "in-memory-ratelimit"

    override suspend fun checkAndIncrement(
        bucket: String,
        subject: String,
        limit: Int,
        windowSeconds: Long,
    ): RateLimitDecision {
        val key = keyBuilder.rateLimitKey(bucket, subject)
        val now = clockProvider.nowEpochMillis()
        val windowMs = (windowSeconds.coerceAtLeast(1L)) * 1_000L
        var updated: WindowCounter? = null

        counters.compute(key) { _, existing ->
            val next =
                if (existing == null || existing.expiresAtEpochMs <= now) {
                    WindowCounter(count = 1L, expiresAtEpochMs = now + windowMs)
                } else {
                    existing.copy(count = existing.count + 1L)
                }
            updated = next
            next
        }

        val current = requireNotNull(updated)
        val remainingMs = (current.expiresAtEpochMs - now).coerceAtLeast(1L)
        val retryAfterSeconds = ((remainingMs + 999L) / 1_000L).coerceAtLeast(1L)
        return RateLimitDecision(
            allowed = current.count <= limit,
            currentCount = current.count,
            limit = limit,
            retryAfterSeconds = retryAfterSeconds,
        )
    }

    override suspend fun checkHealth(): ComponentHealth =
        ComponentHealth(
            component = componentName,
            status = HealthStatus.Healthy,
            latencyMs = 0L,
        )

    override fun close() {
        counters.clear()
    }
}
