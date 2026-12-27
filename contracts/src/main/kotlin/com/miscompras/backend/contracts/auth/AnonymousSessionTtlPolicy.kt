package com.miscompras.backend.contracts.auth

/**
 * Stateless policy contract governing anonymous session TTL bounds (`1..72` hours),
 * expiration checks, and pre-expiration warning thresholds.
 */
interface AnonymousSessionTtlPolicy {
    fun calculateExpiresAtEpochMs(
        ttlHours: Int,
        nowEpochMs: Long,
    ): Long

    fun isExpired(
        expiresAtEpochMs: Long,
        nowEpochMs: Long,
    ): Boolean

    fun warningThresholdEpochMs(
        expiresAtEpochMs: Long,
        leadHours: Int,
    ): Long
}

/**
 * Supervised background job contract for periodically purging expired and revoked
 * anonymous sessions from the relational database.
 */
interface AnonymousSessionCleanupJob : AutoCloseable {
    fun start()

    suspend fun runCleanupOnce(): Int
}
