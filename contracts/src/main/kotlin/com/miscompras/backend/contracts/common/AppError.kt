package com.miscompras.backend.contracts.common

import com.miscompras.core.contracts.ApiErrorCode
import com.miscompras.core.contracts.ApiErrorResponse
import com.miscompras.core.models.ValidationViolation

/**
 * Canonical sealed error taxonomy for all backend boundaries (Ring 0).
 *
 * Every subtype maps deterministically to an [ApiErrorCode], an HTTP status code, and a
 * safe client-facing [ApiErrorResponse] without leaking stack traces, SQL errors, or secrets.
 */
sealed interface AppError {
    val errorCode: ApiErrorCode
    val httpStatus: Int
    val message: String
    val retryable: Boolean
    val details: Map<String, String>

    /** Malformed wire payload or failed deserialization (`400 Bad Request`). */
    data class InvalidPayload(
        override val message: String = "Malformed request payload.",
        override val details: Map<String, String> = emptyMap(),
    ) : AppError {
        override val errorCode: ApiErrorCode = ApiErrorCode.INVALID_PAYLOAD
        override val httpStatus: Int = 400
        override val retryable: Boolean = false
    }

    /** Structured input or invariant validation failure (`422 Unprocessable Entity` / `400`). */
    data class Validation(
        val violations: List<ValidationViolation>,
        override val message: String = "Request failed validation.",
        override val httpStatus: Int = 422,
    ) : AppError {
        init {
            require(violations.isNotEmpty()) { "AppError.Validation requires at least one violation." }
            require(httpStatus in 400..499) { "AppError.Validation httpStatus must be 4xx, got $httpStatus." }
        }

        override val errorCode: ApiErrorCode = ApiErrorCode.VALIDATION_ERROR
        override val retryable: Boolean = false
        override val details: Map<String, String> =
            violations.associate { violation -> violation.field to "${violation.code}: ${violation.message}" }
    }

    /** Zero-Knowledge E2EE envelope rejection (`400` or `413`). */
    data class InvalidEnvelope(
        override val errorCode: ApiErrorCode = ApiErrorCode.INVALID_ENCRYPTED_ENVELOPE,
        override val message: String,
        override val httpStatus: Int =
            if (errorCode == ApiErrorCode.PAYLOAD_BYTE_LIMIT_EXCEEDED) 413 else 400,
        override val details: Map<String, String> = emptyMap(),
    ) : AppError {
        override val retryable: Boolean = false
    }

    /** Missing, expired, or invalid authentication credential (`401 Unauthorized`). */
    data class Unauthorized(
        override val message: String = "Authentication is required or token is invalid.",
        override val details: Map<String, String> = emptyMap(),
    ) : AppError {
        override val errorCode: ApiErrorCode = ApiErrorCode.UNAUTHORIZED
        override val httpStatus: Int = 401
        override val retryable: Boolean = false
    }

    /** Authenticated caller lacks required permissions (`403 Forbidden`). */
    data class Forbidden(
        override val errorCode: ApiErrorCode = ApiErrorCode.FORBIDDEN,
        override val message: String = "You do not have permission to access this resource.",
        override val details: Map<String, String> = emptyMap(),
    ) : AppError {
        override val httpStatus: Int = 403
        override val retryable: Boolean = false
    }

    /** Requested resource does not exist or is not visible (`404 Not Found`). */
    data class NotFound(
        override val message: String,
        override val details: Map<String, String> = emptyMap(),
    ) : AppError {
        override val errorCode: ApiErrorCode = ApiErrorCode.NOT_FOUND
        override val httpStatus: Int = 404
        override val retryable: Boolean = false
    }

    /** HTTP method is not allowed on the target endpoint (`405 Method Not Allowed`). */
    data class MethodNotAllowed(
        override val message: String = "HTTP method is not allowed for this endpoint.",
        override val details: Map<String, String> = emptyMap(),
    ) : AppError {
        override val errorCode: ApiErrorCode = ApiErrorCode.INVALID_PAYLOAD
        override val httpStatus: Int = 405
        override val retryable: Boolean = false
    }

    /** Business state, lifecycle, or idempotency conflict (`409 Conflict`). */
    data class Conflict(
        override val errorCode: ApiErrorCode,
        override val message: String,
        override val retryable: Boolean = false,
        override val details: Map<String, String> = emptyMap(),
    ) : AppError {
        override val httpStatus: Int = 409

        companion object {
            fun idempotencyConflict(
                message: String = "Idempotency-Key was already used with a different request payload.",
                details: Map<String, String> = emptyMap(),
            ): Conflict =
                Conflict(
                    errorCode = ApiErrorCode.IDEMPOTENCY_CONFLICT,
                    message = message,
                    retryable = false,
                    details = details,
                )

            fun idempotencyInProgress(
                retryAfterSeconds: Long,
                message: String = "A request with this Idempotency-Key is currently in progress.",
                details: Map<String, String> = emptyMap(),
            ): Conflict =
                Conflict(
                    errorCode = ApiErrorCode.IDEMPOTENCY_IN_PROGRESS,
                    message = message,
                    retryable = true,
                    details = details + ("retryAfterSeconds" to retryAfterSeconds.coerceAtLeast(1L).toString()),
                )
        }
    }

    /** Request throttled by rate limiting (`429 Too Many Requests`). */
    data class RateLimited(
        override val message: String = "Too many requests. Please retry later.",
        override val details: Map<String, String> = emptyMap(),
    ) : AppError {
        override val errorCode: ApiErrorCode = ApiErrorCode.RATE_LIMIT_EXCEEDED
        override val httpStatus: Int = 429
        override val retryable: Boolean = true
    }

    /** Backing infrastructure outage or timeout (`503 Service Unavailable` or `500`). */
    data class Infrastructure(
        val cause: InfrastructureError,
        override val details: Map<String, String> = emptyMap(),
    ) : AppError {
        override val errorCode: ApiErrorCode =
            when (cause) {
                is InfrastructureError.Unavailable,
                is InfrastructureError.Timeout,
                -> ApiErrorCode.SERVICE_UNAVAILABLE

                is InfrastructureError.Conflict -> ApiErrorCode.IDEMPOTENCY_CONFLICT
                is InfrastructureError.SerializationFailure -> ApiErrorCode.INVALID_PAYLOAD
                is InfrastructureError.Unexpected -> ApiErrorCode.INTERNAL_ERROR
            }

        override val httpStatus: Int =
            when (cause) {
                is InfrastructureError.Unavailable,
                is InfrastructureError.Timeout,
                -> 503

                is InfrastructureError.Conflict -> 409
                is InfrastructureError.SerializationFailure -> 400
                is InfrastructureError.Unexpected -> 500
            }

        override val message: String =
            when (cause) {
                is InfrastructureError.Unavailable,
                is InfrastructureError.Timeout,
                -> "A required service dependency is temporarily unavailable."

                is InfrastructureError.Conflict -> "A conflicting concurrent operation was detected."
                is InfrastructureError.SerializationFailure -> "Unable to process payload representation."
                is InfrastructureError.Unexpected -> "An unexpected internal error occurred."
            }

        override val retryable: Boolean = cause.retryable
    }

    /** Converts this [AppError] to a wire-safe [ApiErrorResponse] attaching optional [requestId]. */
    fun toApiErrorResponse(requestId: String? = null): ApiErrorResponse {
        val mergedDetails =
            buildMap {
                putAll(details)
                if (!requestId.isNullOrBlank()) {
                    put("requestId", requestId)
                }
            }
        return ApiErrorResponse(
            errorCode = errorCode,
            message = message,
            retryable = retryable,
            details = mergedDetails,
        )
    }
}
