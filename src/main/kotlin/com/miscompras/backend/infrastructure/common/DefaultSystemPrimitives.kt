package com.miscompras.backend.infrastructure.common

import com.miscompras.backend.contracts.common.ClockProvider
import com.miscompras.backend.contracts.common.IdGenerator
import java.time.Clock
import java.util.UUID

/**
 * Default UTC system implementation of [ClockProvider].
 */
class DefaultClockProvider(
    private val clock: Clock = Clock.systemUTC(),
) : ClockProvider {
    override fun nowEpochMillis(): Long = clock.millis()

    override fun nowIsoUtc(): String = clock.instant().toString()
}

/**
 * Default UUIDv4 implementation of [IdGenerator].
 */
class DefaultIdGenerator : IdGenerator {
    override fun nextId(): String = UUID.randomUUID().toString()
}
