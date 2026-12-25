package com.miscompras.backend.application.services

import com.miscompras.backend.contracts.common.AppError
import com.miscompras.backend.contracts.common.BackendDomainException
import com.miscompras.backend.contracts.common.ClockProvider
import com.miscompras.backend.contracts.common.IdGenerator
import com.miscompras.backend.contracts.config.RedisConfig
import com.miscompras.backend.contracts.domain.IdempotencyAcquireResult
import com.miscompras.backend.contracts.domain.IdempotencyCoordinator
import com.miscompras.backend.contracts.domain.IdempotencyRecord
import com.miscompras.backend.contracts.domain.IdempotencyState
import com.miscompras.backend.contracts.domain.IdempotencyStore
import com.miscompras.backend.contracts.domain.IdempotentResponse
import java.security.MessageDigest

/**
 * Coordinates atomic `Idempotency-Key` acquisition, SHA-256 payload verification,
 * concurrent `IN_PROGRESS` rejection, replay of `COMPLETED` responses, and `5xx` lock release.
 */
class DefaultIdempotencyCoordinator(
    private val idempotencyStore: IdempotencyStore,
    private val redisConfig: RedisConfig,
    private val clockProvider: ClockProvider,
    private val idGenerator: IdGenerator,
) : IdempotencyCoordinator {
    override suspend fun execute(
        idempotencyKey: String,
        actorId: String,
        routeKey: String,
        rawRequestBody: String,
        block: suspend () -> IdempotentResponse,
    ): IdempotentResponse {
        val requestHash = sha256Hex("$routeKey\n$rawRequestBody")
        val ownerToken = idGenerator.nextId()

        return when (
            val acquireResult =
                idempotencyStore.acquire(
                    idempotencyKey = idempotencyKey,
                    actorId = actorId,
                    routeKey = routeKey,
                    requestHash = requestHash,
                    ownerToken = ownerToken,
                    inProgressTtlSeconds = redisConfig.idempotencyInProgressTtlSeconds,
                )
        ) {
            is IdempotencyAcquireResult.PayloadConflict ->
                throw BackendDomainException(AppError.Conflict.idempotencyConflict(message = acquireResult.message))

            is IdempotencyAcquireResult.InProgress ->
                throw BackendDomainException(
                    AppError.Conflict.idempotencyInProgress(
                        retryAfterSeconds = acquireResult.retryAfterSeconds,
                        message = acquireResult.message,
                    ),
                )

            is IdempotencyAcquireResult.Completed ->
                IdempotentResponse(
                    status = acquireResult.record.responseStatus,
                    bodyJson = acquireResult.record.responseBodyJson,
                    replayed = true,
                )

            is IdempotencyAcquireResult.Acquired ->
                executeAndFinalize(
                    idempotencyKey = idempotencyKey,
                    actorId = actorId,
                    routeKey = routeKey,
                    requestHash = requestHash,
                    ownerToken = acquireResult.ownerToken,
                    block = block,
                )
        }
    }

    private suspend fun executeAndFinalize(
        idempotencyKey: String,
        actorId: String,
        routeKey: String,
        requestHash: String,
        ownerToken: String,
        block: suspend () -> IdempotentResponse,
    ): IdempotentResponse {
        try {
            val response = block()
            if (response.status >= 500) {
                idempotencyStore.release(
                    idempotencyKey = idempotencyKey,
                    actorId = actorId,
                    routeKey = routeKey,
                    ownerToken = ownerToken,
                )
                return response
            }

            val now = clockProvider.nowEpochMillis()
            val completedTtlSeconds = redisConfig.idempotencyCompletedTtlSeconds
            val record =
                IdempotencyRecord(
                    idempotencyKey = idempotencyKey,
                    actorId = actorId,
                    routeKey = routeKey,
                    requestHash = requestHash,
                    state = IdempotencyState.COMPLETED,
                    ownerToken = ownerToken,
                    responseStatus = response.status,
                    responseBodyJson = response.bodyJson,
                    createdAtEpochMs = now,
                    expiresAtEpochMs = now + (completedTtlSeconds * 1_000L),
                )
            idempotencyStore.complete(
                idempotencyKey = idempotencyKey,
                actorId = actorId,
                routeKey = routeKey,
                ownerToken = ownerToken,
                record = record,
                completedTtlSeconds = completedTtlSeconds,
            )
            return response
        } catch (ex: BackendDomainException) {
            if (ex.httpStatus >= 500) {
                idempotencyStore.release(
                    idempotencyKey = idempotencyKey,
                    actorId = actorId,
                    routeKey = routeKey,
                    ownerToken = ownerToken,
                )
            }
            throw ex
        } catch (ex: Throwable) {
            idempotencyStore.release(
                idempotencyKey = idempotencyKey,
                actorId = actorId,
                routeKey = routeKey,
                ownerToken = ownerToken,
            )
            throw ex
        }
    }

    private fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString(separator = "") { byte -> "%02x".format(byte) }
    }
}
