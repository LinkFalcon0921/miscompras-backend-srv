package com.miscompras.backend.infrastructure.security

import com.miscompras.backend.contracts.common.ClockProvider
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Bridges [ClockProvider] to `java.time.Clock` in UTC for deterministic Auth0 JWT verification.
 */
internal class ClockProviderAdapter(
    private val provider: ClockProvider,
) : Clock() {
    override fun getZone(): ZoneId = ZoneOffset.UTC

    override fun withZone(zone: ZoneId): Clock = this

    override fun instant(): Instant = Instant.ofEpochMilli(provider.nowEpochMillis())
}
