package com.miscompras.backend.application.services

import com.miscompras.backend.contracts.common.BackendDomainException
import com.miscompras.core.contracts.ApiErrorCode
import com.miscompras.core.contracts.domain.PolicyDecision

internal fun PolicyDecision.requireAllowed(defaultHttpStatus: Int = 409) {
    if (this is PolicyDecision.Denied) {
        val status =
            when (errorCode) {
                ApiErrorCode.PAYLOAD_BYTE_LIMIT_EXCEEDED -> 413
                ApiErrorCode.INVALID_ENCRYPTED_ENVELOPE,
                ApiErrorCode.VALIDATION_ERROR,
                ApiErrorCode.INVALID_PAYLOAD,
                -> 400
                ApiErrorCode.FORBIDDEN,
                ApiErrorCode.FORBIDDEN_NOT_OWNER,
                -> 403
                ApiErrorCode.NOT_FOUND -> 404
                else -> defaultHttpStatus
            }
        throw BackendDomainException(
            errorCode = errorCode,
            httpStatus = status,
            message = reason,
        )
    }
}
