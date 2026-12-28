package com.miscompras.backend.errors

import com.miscompras.backend.contracts.common.BackendDomainException
import com.miscompras.backend.contracts.security.AuthenticatedPrincipalPayload
import com.miscompras.backend.infrastructure.db.repositories.SqlExceptionMapper
import com.miscompras.core.contracts.ApiErrorCode
import com.miscompras.core.contracts.ApiHeaders
import com.miscompras.core.contracts.ErrorCategory
import com.miscompras.core.contracts.ErrorHandlerChainLink
import com.miscompras.core.contracts.StandardErrorCodes
import com.miscompras.core.contracts.StandardErrorResponse
import com.miscompras.core.contracts.toErrorCategory
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.ContentTransformationException
import io.lettuce.core.RedisException
import kotlinx.serialization.SerializationException
import org.jetbrains.exposed.v1.exceptions.ExposedSQLException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.sql.SQLException
import java.sql.SQLTransientException

private const val DEFAULT_RETRY_AFTER_SECONDS = 60L
private const val GENERIC_INTERNAL_MESSAGE = "An unexpected internal error occurred."
private val SENSITIVE_DETAIL_KEYS =
    setOf("authorization", "token", "rawtoken", "secret", "password", "envelope", "ciphertext", "encrypted")

private fun Map<String, String>.sanitizeDetails(): Map<String, String> =
    filterKeys { key ->
        val normalized = key.lowercase()
        SENSITIVE_DETAIL_KEYS.none { marker -> normalized.contains(marker) }
    }

/**
 * 1. Treats SSE client channel closures as a silent graceful disconnect (logged at DEBUG).
 */
class SseClientDisconnectErrorHandler : ErrorHandlerChainLink<ErrorHandlingContext, ErrorHandlingOutcome>() {
    override fun tryHandle(
        cause: Throwable,
        context: ErrorHandlingContext,
    ): ErrorHandlingOutcome? = if (cause.isClientDisconnect()) ErrorHandlingOutcome.SilentDisconnect else null
}

/**
 * 2. Maps rate-limit violations to HTTP 429 with `Retry-After` header and `retry_after_seconds`.
 */
class RateLimitErrorHandler : ErrorHandlerChainLink<ErrorHandlingContext, ErrorHandlingOutcome>() {
    override fun tryHandle(
        cause: Throwable,
        context: ErrorHandlingContext,
    ): ErrorHandlingOutcome? {
        if (cause !is BackendDomainException) return null
        if (cause.errorCode != ApiErrorCode.RATE_LIMIT_EXCEEDED && cause.httpStatus != 429) return null

        val retryAfterSeconds =
            cause.details["retryAfterSeconds"]?.toLongOrNull()?.coerceAtLeast(1L)
                ?: DEFAULT_RETRY_AFTER_SECONDS
        val safeDetails = (cause.details - "retryAfterSeconds").sanitizeDetails()

        return ErrorHandlingOutcome.HttpError(
            httpStatus = 429,
            body =
                StandardErrorResponse(
                    code = StandardErrorCodes.RATE_LIMIT_EXCEEDED,
                    category = ApiErrorCode.RATE_LIMIT_EXCEEDED.toErrorCategory(),
                    message = cause.message,
                    requestId = context.requestId,
                    retryAfterSeconds = retryAfterSeconds,
                    details = safeDetails,
                ),
            logSeverity = ErrorLogSeverity.WARN,
            headers = mapOf(ApiHeaders.RETRY_AFTER to retryAfterSeconds.toString()),
        )
    }
}

/**
 * 3. Maps authentication (401) and authorization (403) domain failures.
 */
class AuthErrorHandler : ErrorHandlerChainLink<ErrorHandlingContext, ErrorHandlingOutcome>() {
    override fun tryHandle(
        cause: Throwable,
        context: ErrorHandlingContext,
    ): ErrorHandlingOutcome? {
        if (cause !is BackendDomainException) return null
        val category = cause.errorCode.toErrorCategory()
        if (cause.httpStatus != 401 && cause.httpStatus != 403 && category != ErrorCategory.AUTH) return null

        val code =
            when {
                cause.errorCode == ApiErrorCode.UNAUTHORIZED &&
                    cause.details["reason"] == AuthenticatedPrincipalPayload.ERROR_CODE_ANONYMOUS_SESSION_EXPIRED ->
                    AuthenticatedPrincipalPayload.ERROR_CODE_ANONYMOUS_SESSION_EXPIRED

                cause.errorCode == ApiErrorCode.UNAUTHORIZED -> StandardErrorCodes.UNAUTHORIZED
                cause.errorCode == ApiErrorCode.FORBIDDEN -> StandardErrorCodes.FORBIDDEN
                else -> cause.errorCode.name
            }

        return ErrorHandlingOutcome.HttpError(
            httpStatus = cause.httpStatus,
            body =
                StandardErrorResponse(
                    code = code,
                    category = category,
                    message = cause.message,
                    requestId = context.requestId,
                    details = cause.details.sanitizeDetails(),
                ),
            logSeverity = ErrorLogSeverity.WARN,
        )
    }
}

/**
 * 4. Maps malformed JSON / request transformation / payload & domain validation failures (400 / 405 / 413 / 422)
 * without ever exposing `EncryptedEnvelope` contents or raw request payloads.
 */
class ValidationErrorHandler : ErrorHandlerChainLink<ErrorHandlingContext, ErrorHandlingOutcome>() {
    override fun tryHandle(
        cause: Throwable,
        context: ErrorHandlingContext,
    ): ErrorHandlingOutcome? =
        when (cause) {
            is SerializationException ->
                invalidPayloadOutcome(
                    httpStatus = 400,
                    message = "Malformed JSON payload.",
                    requestId = context.requestId,
                )

            is BadRequestException ->
                invalidPayloadOutcome(
                    httpStatus = 400,
                    message = "Invalid request parameters or body.",
                    requestId = context.requestId,
                )

            is ContentTransformationException ->
                invalidPayloadOutcome(
                    httpStatus = 400,
                    message = "Unable to deserialize request body.",
                    requestId = context.requestId,
                )

            is BackendDomainException -> {
                val category = cause.errorCode.toErrorCategory()
                val isValidationStatus = cause.httpStatus in setOf(400, 405, 413, 422)
                if (!isValidationStatus && category != ErrorCategory.VALIDATION) {
                    null
                } else {
                    val code =
                        if (cause.errorCode == ApiErrorCode.VALIDATION_ERROR) {
                            StandardErrorCodes.VALIDATION_ERROR
                        } else {
                            cause.errorCode.name
                        }
                    ErrorHandlingOutcome.HttpError(
                        httpStatus = cause.httpStatus,
                        body =
                            StandardErrorResponse(
                                code = code,
                                category = category,
                                message = cause.message,
                                requestId = context.requestId,
                                details = cause.details.sanitizeDetails(),
                            ),
                        logSeverity = ErrorLogSeverity.INFO,
                    )
                }
            }

            else -> null
        }

    private fun invalidPayloadOutcome(
        httpStatus: Int,
        message: String,
        requestId: String?,
    ): ErrorHandlingOutcome.HttpError =
        ErrorHandlingOutcome.HttpError(
            httpStatus = httpStatus,
            body =
                StandardErrorResponse(
                    code = ApiErrorCode.INVALID_PAYLOAD.name,
                    category = ApiErrorCode.INVALID_PAYLOAD.toErrorCategory(),
                    message = message,
                    requestId = requestId,
                ),
            logSeverity = ErrorLogSeverity.INFO,
        )
}

/**
 * 5. Maps optimistic locking, idempotency, and state conflicts (HTTP 409).
 */
class ConflictErrorHandler : ErrorHandlerChainLink<ErrorHandlingContext, ErrorHandlingOutcome>() {
    override fun tryHandle(
        cause: Throwable,
        context: ErrorHandlingContext,
    ): ErrorHandlingOutcome? {
        if (cause !is BackendDomainException) return null
        val category = cause.errorCode.toErrorCategory()
        if (cause.httpStatus != 409 && category != ErrorCategory.CONFLICT) return null

        val code =
            when (cause.errorCode) {
                ApiErrorCode.OPTIMISTIC_LOCK_CONFLICT -> StandardErrorCodes.OPTIMISTIC_LOCK_CONFLICT
                ApiErrorCode.IDEMPOTENCY_CONFLICT -> StandardErrorCodes.IDEMPOTENCY_CONFLICT
                else -> cause.errorCode.name
            }
        val retryAfterSeconds =
            if (cause.errorCode == ApiErrorCode.IDEMPOTENCY_IN_PROGRESS) {
                cause.details["retryAfterSeconds"]?.toLongOrNull()?.coerceAtLeast(1L)
            } else {
                null
            }
        val headers =
            if (retryAfterSeconds != null) {
                mapOf(ApiHeaders.RETRY_AFTER to retryAfterSeconds.toString())
            } else {
                emptyMap()
            }

        return ErrorHandlingOutcome.HttpError(
            httpStatus = cause.httpStatus,
            body =
                StandardErrorResponse(
                    code = code,
                    category = category,
                    message = cause.message,
                    requestId = context.requestId,
                    retryAfterSeconds = retryAfterSeconds,
                    details = (cause.details - "retryAfterSeconds").sanitizeDetails(),
                ),
            logSeverity = ErrorLogSeverity.INFO,
            headers = headers,
        )
    }
}

/**
 * 6. Maps missing resources (HTTP 404).
 */
class NotFoundErrorHandler : ErrorHandlerChainLink<ErrorHandlingContext, ErrorHandlingOutcome>() {
    override fun tryHandle(
        cause: Throwable,
        context: ErrorHandlingContext,
    ): ErrorHandlingOutcome? {
        if (cause !is BackendDomainException) return null
        if (cause.httpStatus != 404 && cause.errorCode != ApiErrorCode.NOT_FOUND) return null

        return ErrorHandlingOutcome.HttpError(
            httpStatus = 404,
            body =
                StandardErrorResponse(
                    code = StandardErrorCodes.NOT_FOUND,
                    category = ApiErrorCode.NOT_FOUND.toErrorCategory(),
                    message = cause.message,
                    requestId = context.requestId,
                    details = cause.details.sanitizeDetails(),
                ),
            logSeverity = ErrorLogSeverity.INFO,
        )
    }
}

/**
 * 7. Translates uncaught Exposed/JDBC SQL exceptions via [SqlExceptionMapper] without leaking
 * table names, columns, constraints, or raw SQL.
 */
class SqlPersistenceErrorHandler(
    private val sqlExceptionMapper: SqlExceptionMapper,
) : ErrorHandlerChainLink<ErrorHandlingContext, ErrorHandlingOutcome>() {
    override fun tryHandle(
        cause: Throwable,
        context: ErrorHandlingContext,
    ): ErrorHandlingOutcome? {
        if (cause is SQLTransientException) return null
        if (cause !is ExposedSQLException && cause !is SQLException) return null

        val mapped = sqlExceptionMapper.toDomainException(cause)
        val severity =
            if (mapped.httpStatus >= 500) {
                ErrorLogSeverity.ERROR
            } else {
                ErrorLogSeverity.WARN
            }
        val code =
            when (mapped.errorCode) {
                ApiErrorCode.IDEMPOTENCY_CONFLICT -> StandardErrorCodes.IDEMPOTENCY_CONFLICT
                ApiErrorCode.VALIDATION_ERROR -> StandardErrorCodes.VALIDATION_ERROR
                ApiErrorCode.SERVICE_UNAVAILABLE -> StandardErrorCodes.SERVICE_UNAVAILABLE
                ApiErrorCode.INTERNAL_ERROR -> StandardErrorCodes.INTERNAL_ERROR
                else -> mapped.errorCode.name
            }

        return ErrorHandlingOutcome.HttpError(
            httpStatus = mapped.httpStatus,
            body =
                StandardErrorResponse(
                    code = code,
                    category = mapped.errorCode.toErrorCategory(),
                    message = if (mapped.httpStatus >= 500) GENERIC_INTERNAL_MESSAGE else mapped.message,
                    requestId = context.requestId,
                ),
            logSeverity = severity,
        )
    }
}

/**
 * 8. Maps transient Valkey/Hikari/network dependency failures to HTTP 503 `SERVICE_UNAVAILABLE`.
 */
class DependencyErrorHandler : ErrorHandlerChainLink<ErrorHandlingContext, ErrorHandlingOutcome>() {
    override fun tryHandle(
        cause: Throwable,
        context: ErrorHandlingContext,
    ): ErrorHandlingOutcome? {
        if (cause is BackendDomainException) {
            val category = cause.errorCode.toErrorCategory()
            if (cause.httpStatus != 503 && cause.errorCode != ApiErrorCode.SERVICE_UNAVAILABLE && category != ErrorCategory.DEPENDENCY) {
                return null
            }
            return ErrorHandlingOutcome.HttpError(
                httpStatus = 503,
                body =
                    StandardErrorResponse(
                        code = StandardErrorCodes.SERVICE_UNAVAILABLE,
                        category = ApiErrorCode.SERVICE_UNAVAILABLE.toErrorCategory(),
                        message = cause.message,
                        requestId = context.requestId,
                    ),
                logSeverity = ErrorLogSeverity.ERROR,
            )
        }

        val isTransientDependencyFailure =
            generateSequence(cause) { it.cause }
                .take(16)
                .any { ex ->
                    ex is RedisException ||
                        ex is SQLTransientException ||
                        ex is ConnectException ||
                        ex is SocketTimeoutException
                }
        if (!isTransientDependencyFailure) return null

        return ErrorHandlingOutcome.HttpError(
            httpStatus = 503,
            body =
                StandardErrorResponse(
                    code = StandardErrorCodes.SERVICE_UNAVAILABLE,
                    category = ApiErrorCode.SERVICE_UNAVAILABLE.toErrorCategory(),
                    message = "A required backend dependency is temporarily unavailable.",
                    requestId = context.requestId,
                ),
            logSeverity = ErrorLogSeverity.ERROR,
        )
    }
}

/**
 * 9. Guaranteed terminal fallback returning HTTP 500 `INTERNAL_ERROR` with a fixed Zero-Knowledge message.
 */
class DefaultFallbackErrorHandler : ErrorHandlerChainLink<ErrorHandlingContext, ErrorHandlingOutcome>() {
    override fun tryHandle(
        cause: Throwable,
        context: ErrorHandlingContext,
    ): ErrorHandlingOutcome =
        ErrorHandlingOutcome.HttpError(
            httpStatus = 500,
            body =
                StandardErrorResponse(
                    code = StandardErrorCodes.INTERNAL_ERROR,
                    category = ErrorCategory.INTERNAL,
                    message = GENERIC_INTERNAL_MESSAGE,
                    requestId = context.requestId,
                ),
            logSeverity = ErrorLogSeverity.ERROR,
        )
}
