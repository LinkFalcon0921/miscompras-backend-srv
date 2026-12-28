package com.miscompras.backend.contracts.config

import com.miscompras.backend.contracts.common.SafeObjectLogFormatter

/**
 * Fail-fast configuration for anonymous device-bound sessions (`0.8.0`).
 *
 * Enforces a hard upper bound of [MAX_TTL_HOURS] (72 hours / 3 days) and redacts
 * [deviceHashPepper] in `toString()`.
 */
data class AnonymousAuthConfig(
    val ttlHours: Long = DEFAULT_TTL_HOURS,
    val baseTtlHours: Long = minOf(DEFAULT_BASE_TTL_HOURS, ttlHours),
    val deviceHashPepper: String = DEFAULT_DEV_PEPPER,
    val previousDeviceHashPepper: String? = null,
    val cleanupIntervalSeconds: Long = DEFAULT_CLEANUP_INTERVAL_SECONDS,
    val revokedRetentionSeconds: Long = DEFAULT_REVOKED_RETENTION_SECONDS,
    val deviceRequestsPerMinute: Int = DEFAULT_DEVICE_RPM,
) {
    init {
        require(ttlHours in MIN_TTL_HOURS..MAX_TTL_HOURS) {
            "AnonymousAuthConfig.ttlHours must be in $MIN_TTL_HOURS..$MAX_TTL_HOURS, got $ttlHours."
        }
        require(baseTtlHours in MIN_TTL_HOURS..ttlHours) {
            "AnonymousAuthConfig.baseTtlHours must be in $MIN_TTL_HOURS..$ttlHours, got $baseTtlHours."
        }
        require(deviceHashPepper.isNotBlank()) {
            "AnonymousAuthConfig.deviceHashPepper must not be blank."
        }
        require(previousDeviceHashPepper == null || previousDeviceHashPepper.isNotBlank()) {
            "AnonymousAuthConfig.previousDeviceHashPepper must be null or non-blank."
        }
        require(previousDeviceHashPepper == null || previousDeviceHashPepper != deviceHashPepper) {
            "AnonymousAuthConfig.previousDeviceHashPepper must differ from deviceHashPepper."
        }
        require(cleanupIntervalSeconds > 0L) {
            "AnonymousAuthConfig.cleanupIntervalSeconds must be > 0, got $cleanupIntervalSeconds."
        }
        require(revokedRetentionSeconds >= 0L) {
            "AnonymousAuthConfig.revokedRetentionSeconds must be >= 0, got $revokedRetentionSeconds."
        }
        require(deviceRequestsPerMinute > 0) {
            "AnonymousAuthConfig.deviceRequestsPerMinute must be > 0, got $deviceRequestsPerMinute."
        }
    }

    val ttlMillis: Long
        get() = ttlHours * MILLIS_PER_HOUR

    val cleanupIntervalMillis: Long
        get() = cleanupIntervalSeconds * 1_000L

    val revokedRetentionMillis: Long
        get() = revokedRetentionSeconds * 1_000L

    override fun toString(): String =
        SafeObjectLogFormatter.format(
            "AnonymousAuthConfig",
            "ttlHours" to ttlHours,
            "baseTtlHours" to baseTtlHours,
            "deviceHashPepper" to deviceHashPepper,
            "previousDeviceHashPepper" to previousDeviceHashPepper,
            "cleanupIntervalSeconds" to cleanupIntervalSeconds,
            "revokedRetentionSeconds" to revokedRetentionSeconds,
            "deviceRequestsPerMinute" to deviceRequestsPerMinute,
        )

    companion object {
        const val MIN_TTL_HOURS: Long = 1L
        const val MAX_TTL_HOURS: Long = 72L
        const val DEFAULT_TTL_HOURS: Long = 72L
        const val DEFAULT_BASE_TTL_HOURS: Long = 24L
        const val DEFAULT_DEVICE_RPM: Int = 5
        const val MILLIS_PER_HOUR: Long = 3_600_000L
        const val DEFAULT_CLEANUP_INTERVAL_SECONDS: Long = 3_600L
        const val DEFAULT_REVOKED_RETENTION_SECONDS: Long = 86_400L
        const val DEFAULT_DEV_PEPPER: String = "miscompras-local-dev-anonymous-pepper"
    }
}
