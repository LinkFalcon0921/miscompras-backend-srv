package com.miscompras.backend.contracts.common

import com.miscompras.core.contracts.ApiErrorCode

/**
 * Typed domain/application exception mapped uniformly to [com.miscompras.core.contracts.ApiErrorResponse]
 * at the transport boundary without leaking internal stack traces or infrastructure details.
 */
open class BackendDomainException(
    val errorCode: ApiErrorCode,
    val httpStatus: Int,
    override val message: String,
    val retryable: Boolean = false,
    val details: Map<String, String> = emptyMap(),
    cause: Throwable? = null,
) : RuntimeException(message, cause) {
    constructor(
        error: AppError,
        cause: Throwable? = null,
    ) : this(
        errorCode = error.errorCode,
        httpStatus = error.httpStatus,
        message = error.message,
        retryable = error.retryable,
        details = error.details,
        cause = cause,
    )

    init {
        require(httpStatus in 400..599) {
            "BackendDomainException httpStatus must be an HTTP error status (400..599), got $httpStatus."
        }
        require(message.isNotBlank()) {
            "BackendDomainException message must not be blank."
        }
    }
}
