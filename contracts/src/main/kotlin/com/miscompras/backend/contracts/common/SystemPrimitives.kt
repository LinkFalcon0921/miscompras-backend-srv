package com.miscompras.backend.contracts.common

/**
 * Deterministic time source port to avoid coupling services and tests to system clocks.
 */
interface ClockProvider {
    fun nowEpochMillis(): Long

    fun nowIsoUtc(): String
}

/**
 * Identifier generation port (e.g., UUIDv4, UUIDv7, ULID) injected via DI.
 */
interface IdGenerator {
    fun nextId(): String
}
