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
    val deviceHashPepper: String = DEFAULT_DEV_PEPPER,
) {
    init {
        require(ttlHours in MIN_TTL_HOURS..MAX_TTL_HOURS) {
            "AnonymousAuthConfig.ttlHours must be in $MIN_TTL_HOURS..$MAX_TTL_HOURS, got $ttlHours."
        }
        require(deviceHashPepper.isNotBlank()) {
            "AnonymousAuthConfig.deviceHashPepper must not be blank."
        }
    }

    val ttlMillis: Long
        get() = ttlHours * MILLIS_PER_HOUR

    override fun toString(): String =
        SafeObjectLogFormatter.format(
            "AnonymousAuthConfig",
            "ttlHours" to ttlHours,
            "deviceHashPepper" to deviceHashPepper,
        )

    companion object {
        const val MIN_TTL_HOURS: Long = 1L
        const val MAX_TTL_HOURS: Long = 72L
        const val DEFAULT_TTL_HOURS: Long = 72L
        const val MILLIS_PER_HOUR: Long = 3_600_000L
        const val DEFAULT_DEV_PEPPER: String = "miscompras-local-dev-anonymous-pepper"
    }
}
