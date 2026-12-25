package com.miscompras.backend.infrastructure.redis

import com.miscompras.backend.application.services.CacheKeyBuilder
import com.miscompras.backend.contracts.common.ClockProvider
import com.miscompras.backend.contracts.domain.IdempotencyAcquireResult
import com.miscompras.backend.contracts.domain.IdempotencyRecord
import com.miscompras.backend.contracts.domain.IdempotencyState
import com.miscompras.backend.contracts.domain.IdempotencyStore
import java.util.concurrent.ConcurrentHashMap

/**
 * Thread-safe in-memory [IdempotencyStore] mirroring Valkey atomic `ownerToken` CAS/CAD
 * semantics and deterministic [ClockProvider] expiration.
 */
class InMemoryIdempotencyStore(
    private val keyBuilder: CacheKeyBuilder,
    private val clockProvider: ClockProvider,
) : IdempotencyStore {
    private val records = ConcurrentHashMap<String, IdempotencyRecord>()

    override suspend fun acquire(
        idempotencyKey: String,
        actorId: String,
        routeKey: String,
        requestHash: String,
        ownerToken: String,
        inProgressTtlSeconds: Long,
    ): IdempotencyAcquireResult {
        val key = keyBuilder.idempotencyKey(actorId, idempotencyKey)
        val now = clockProvider.nowEpochMillis()
        var outcome: IdempotencyAcquireResult? = null

        records.compute(key) { _, existing ->
            val active = existing?.takeIf { it.expiresAtEpochMs > now }
            if (active == null) {
                outcome = IdempotencyAcquireResult.Acquired(ownerToken)
                IdempotencyRecord(
                    idempotencyKey = idempotencyKey,
                    actorId = actorId,
                    routeKey = routeKey,
                    requestHash = requestHash,
                    state = IdempotencyState.IN_PROGRESS,
                    ownerToken = ownerToken,
                    responseStatus = 0,
                    responseBodyJson = "",
                    createdAtEpochMs = now,
                    expiresAtEpochMs = now + (inProgressTtlSeconds.coerceAtLeast(1L) * 1_000L),
                )
            } else if (active.requestHash != requestHash) {
                outcome = IdempotencyAcquireResult.PayloadConflict()
                active
            } else if (active.state == IdempotencyState.IN_PROGRESS) {
                val remainingMs = (active.expiresAtEpochMs - now).coerceAtLeast(1L)
                val retryAfter = ((remainingMs + 999L) / 1_000L).coerceAtLeast(1L)
                outcome = IdempotencyAcquireResult.InProgress(retryAfterSeconds = retryAfter)
                active
            } else {
                outcome = IdempotencyAcquireResult.Completed(active)
                active
            }
        }

        return requireNotNull(outcome)
    }

    override suspend fun complete(
        idempotencyKey: String,
        actorId: String,
        routeKey: String,
        ownerToken: String,
        record: IdempotencyRecord,
        completedTtlSeconds: Long,
    ): Boolean {
        val key = keyBuilder.idempotencyKey(actorId, idempotencyKey)
        val now = clockProvider.nowEpochMillis()
        var updated = false

        records.computeIfPresent(key) { _, existing ->
            if (existing.ownerToken == ownerToken && existing.expiresAtEpochMs > now) {
                updated = true
                record.copy(
                    state = IdempotencyState.COMPLETED,
                    ownerToken = ownerToken,
                    createdAtEpochMs = now,
                    expiresAtEpochMs = now + (completedTtlSeconds.coerceAtLeast(1L) * 1_000L),
                )
            } else {
                existing
            }
        }

        return updated
    }

    override suspend fun release(
        idempotencyKey: String,
        actorId: String,
        routeKey: String,
        ownerToken: String,
    ): Boolean {
        val key = keyBuilder.idempotencyKey(actorId, idempotencyKey)
        var removed = false

        records.computeIfPresent(key) { _, existing ->
            if (existing.ownerToken == ownerToken) {
                removed = true
                null
            } else {
                existing
            }
        }

        return removed
    }

    override suspend fun find(
        idempotencyKey: String,
        actorId: String,
        routeKey: String,
    ): IdempotencyRecord? {
        val key = keyBuilder.idempotencyKey(actorId, idempotencyKey)
        val now = clockProvider.nowEpochMillis()
        val existing = records[key] ?: return null
        if (existing.expiresAtEpochMs <= now) {
            records.remove(key, existing)
            return null
        }
        return existing
    }
}
