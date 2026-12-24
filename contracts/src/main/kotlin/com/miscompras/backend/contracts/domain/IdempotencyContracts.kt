package com.miscompras.backend.contracts.domain

import com.miscompras.core.contracts.ApiErrorCode

/**
 * Stored idempotency receipt preventing duplicate execution of retried mutating requests
 * identified by `Idempotency-Key`.
 */
data class IdempotencyRecord(
    val idempotencyKey: String,
    val actorId: String,
    val routeKey: String,
    val requestHash: String,
    val responseStatus: Int,
    val responseBodyJson: String,
    val createdAtEpochMs: Long,
    val expiresAtEpochMs: Long,
) {
    init {
        require(idempotencyKey.isNotBlank()) { "IdempotencyRecord.idempotencyKey must not be blank." }
        require(actorId.isNotBlank()) { "IdempotencyRecord.actorId must not be blank." }
        require(routeKey.isNotBlank()) { "IdempotencyRecord.routeKey must not be blank." }
        require(requestHash.isNotBlank()) { "IdempotencyRecord.requestHash must not be blank." }
        require(expiresAtEpochMs >= createdAtEpochMs) {
            "IdempotencyRecord.expiresAtEpochMs must be >= createdAtEpochMs."
        }
    }
}

/**
 * Outcome of attempting to reserve or replay an idempotency key.
 */
sealed interface IdempotencyCheckResult {
    data object Proceed : IdempotencyCheckResult

    data class Replay(
        val record: IdempotencyRecord,
    ) : IdempotencyCheckResult

    data class PayloadConflict(
        val errorCode: ApiErrorCode = ApiErrorCode.IDEMPOTENCY_CONFLICT,
        val message: String = "Idempotency-Key was already used with a different request payload.",
    ) : IdempotencyCheckResult
}

/**
 * Port for storing and checking `Idempotency-Key` records across retries.
 */
interface IdempotencyStore {
    suspend fun check(
        idempotencyKey: String,
        actorId: String,
        routeKey: String,
        requestHash: String,
    ): IdempotencyCheckResult

    suspend fun save(record: IdempotencyRecord)
}
