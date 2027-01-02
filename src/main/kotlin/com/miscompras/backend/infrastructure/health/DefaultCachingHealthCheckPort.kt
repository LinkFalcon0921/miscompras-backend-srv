package com.miscompras.backend.infrastructure.health

import com.miscompras.backend.contracts.common.ClockProvider
import com.miscompras.backend.contracts.health.AggregatedHealthReport
import com.miscompras.backend.contracts.health.HealthCheckPort
import com.miscompras.backend.contracts.health.HealthStatus
import java.util.concurrent.atomic.AtomicReference

/**
 * Lock-free decorator around [HealthCheckPort] caching healthy `/health/ready` reports in memory.
 *
 * Both enablement and TTL (in milliseconds, default `3_600_000` ms = 1 hour) are evaluated
 * dynamically via feature flags (Unleash -> `.env` -> default), allowing runtime tuning without
 * restarting the server. Degraded/unhealthy reports are never cached so recovery is immediate.
 */
class DefaultCachingHealthCheckPort(
    private val delegate: HealthCheckPort,
    private val clockProvider: ClockProvider,
    private val isCacheEnabled: () -> Boolean,
    private val ttlMsProvider: () -> Long,
) : HealthCheckPort {
    private data class CachedReport(
        val report: AggregatedHealthReport,
        val cachedAtEpochMs: Long,
    )

    private val cached = AtomicReference<CachedReport?>(null)

    override fun checkLiveness(): HealthStatus = delegate.checkLiveness()

    override suspend fun checkReadiness(): AggregatedHealthReport {
        val enabled = isCacheEnabled()
        val ttlMs = ttlMsProvider()
        if (!enabled || ttlMs <= 0L) {
            cached.set(null)
            return delegate.checkReadiness()
        }

        val now = clockProvider.nowEpochMillis()
        val current = cached.get()
        if (current != null && (now - current.cachedAtEpochMs) in 0L until ttlMs) {
            return current.report
        }

        val fresh = delegate.checkReadiness()
        if (fresh.status is HealthStatus.Healthy) {
            cached.set(CachedReport(report = fresh, cachedAtEpochMs = now))
        } else {
            cached.set(null)
        }
        return fresh
    }

    companion object {
        const val TTL_FLAG_KEY: String = "health.readiness.cache.ttl.ms"
        const val TTL_ENV_KEY: String = "HEALTH_READINESS_CACHE_TTL_MS"
        const val DEFAULT_TTL_MS: Long = 3_600_000L
    }
}
