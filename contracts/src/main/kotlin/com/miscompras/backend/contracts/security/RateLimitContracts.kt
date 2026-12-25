package com.miscompras.backend.contracts.security

import com.miscompras.backend.contracts.health.HealthCheckable

/**
 * Result of an atomic distributed rate-limit window evaluation.
 */
data class RateLimitDecision(
    val allowed: Boolean,
    val currentCount: Long,
    val limit: Int,
    val retryAfterSeconds: Long,
) {
    init {
        require(limit > 0) { "RateLimitDecision.limit must be > 0, got $limit." }
        require(currentCount >= 0L) { "RateLimitDecision.currentCount must be >= 0, got $currentCount." }
        require(retryAfterSeconds >= 0L) { "RateLimitDecision.retryAfterSeconds must be >= 0, got $retryAfterSeconds." }
    }
}

/**
 * Port for distributed, atomic rate-limit counters backed by Valkey or an in-memory fallback.
 */
interface DistributedRateLimitStore :
    AutoCloseable,
    HealthCheckable {
    suspend fun checkAndIncrement(
        bucket: String,
        subject: String,
        limit: Int,
        windowSeconds: Long,
    ): RateLimitDecision
}
