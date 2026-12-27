package com.miscompras.backend.application.services

import com.miscompras.backend.contracts.auth.AnonymousSessionTtlPolicy
import com.miscompras.backend.contracts.config.AnonymousAuthConfig

/**
 * Pure stateless [AnonymousSessionTtlPolicy] validating the `1..72` hour TTL range
 * and computing expiration and pre-expiration warning timestamps.
 */
class DefaultAnonymousSessionTtlPolicy : AnonymousSessionTtlPolicy {
    override fun calculateExpiresAtEpochMs(
        ttlHours: Int,
        nowEpochMs: Long,
    ): Long {
        require(ttlHours.toLong() in AnonymousAuthConfig.MIN_TTL_HOURS..AnonymousAuthConfig.MAX_TTL_HOURS) {
            "ttlHours must be in ${AnonymousAuthConfig.MIN_TTL_HOURS}..${AnonymousAuthConfig.MAX_TTL_HOURS}, got $ttlHours."
        }
        return nowEpochMs + ttlHours.toLong() * AnonymousAuthConfig.MILLIS_PER_HOUR
    }

    override fun isExpired(
        expiresAtEpochMs: Long,
        nowEpochMs: Long,
    ): Boolean = nowEpochMs >= expiresAtEpochMs

    override fun warningThresholdEpochMs(
        expiresAtEpochMs: Long,
        leadHours: Int,
    ): Long {
        require(leadHours >= 0) { "leadHours must be >= 0, got $leadHours." }
        return (expiresAtEpochMs - leadHours.toLong() * AnonymousAuthConfig.MILLIS_PER_HOUR).coerceAtLeast(0L)
    }
}
