package com.miscompras.backend.contracts.domain

import com.miscompras.core.contracts.ApiErrorCode

/**
 * Lifecycle state of a distributed idempotency record.
 */
enum class IdempotencyState {
    IN_PROGRESS,
    COMPLETED,
}

/**
 * Stored idempotency receipt preventing duplicate execution of retried mutating requests
 * identified by `Idempotency-Key`.
 */
data class IdempotencyRecord(
    val idempotencyKey: String,
    val actorId: String,
    val routeKey: String,
    val requestHash: String,
    val state: IdempotencyState = IdempotencyState.COMPLETED,
    val ownerToken: String = "",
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
 * Outcome of attempting to atomically acquire or replay an idempotency key.
 */
sealed interface IdempotencyAcquireResult {
    data class Acquired(
        val ownerToken: String,
    ) : IdempotencyAcquireResult

    data class Completed(
        val record: IdempotencyRecord,
    ) : IdempotencyAcquireResult

    data class InProgress(
        val retryAfterSeconds: Long,
        val errorCode: ApiErrorCode = ApiErrorCode.IDEMPOTENCY_IN_PROGRESS,
        val message: String = "A request with this Idempotency-Key is currently in progress.",
    ) : IdempotencyAcquireResult

    data class PayloadConflict(
        val errorCode: ApiErrorCode = ApiErrorCode.IDEMPOTENCY_CONFLICT,
        val message: String = "Idempotency-Key was already used with a different request payload.",
    ) : IdempotencyAcquireResult
}

/**
 * Port for atomic acquisition, completion, and release of `Idempotency-Key` records across retries.
 */
interface IdempotencyStore {
    suspend fun acquire(
        idempotencyKey: String,
        actorId: String,
        routeKey: String,
        requestHash: String,
        ownerToken: String,
        inProgressTtlSeconds: Long,
    ): IdempotencyAcquireResult

    suspend fun complete(
        idempotencyKey: String,
        actorId: String,
        routeKey: String,
        ownerToken: String,
        record: IdempotencyRecord,
        completedTtlSeconds: Long,
    ): Boolean

    suspend fun release(
        idempotencyKey: String,
        actorId: String,
        routeKey: String,
        ownerToken: String,
    ): Boolean

    suspend fun find(
        idempotencyKey: String,
        actorId: String,
        routeKey: String,
    ): IdempotencyRecord?
}

/**
 * Response captured or replayed by [IdempotencyCoordinator].
 */
data class IdempotentResponse(
    val status: Int,
    val bodyJson: String,
    val replayed: Boolean = false,
)

/**
 * Application-layer coordinator enforcing atomic at-most-once execution for mutating requests.
 */
interface IdempotencyCoordinator {
    suspend fun execute(
        idempotencyKey: String,
        actorId: String,
        routeKey: String,
        rawRequestBody: String,
        completedTtlSecondsOverride: Long? = null,
        block: suspend () -> IdempotentResponse,
    ): IdempotentResponse
}
