package com.miscompras.backend.errors

import com.miscompras.core.contracts.ApiHeaders
import com.miscompras.core.contracts.ErrorHandlerChainLink
import com.miscompras.core.contracts.StandardErrorResponse
import com.miscompras.core.contracts.flags.FlagAccessError
import com.miscompras.core.contracts.flags.FlagAccessException

/**
 * Adapter [ErrorHandlerChainLink] mapping [FlagAccessException] into [ErrorHandlingOutcome.HttpError]
 * with Zero-Knowledge [StandardErrorResponse] (`snake_case`) and `Retry-After` headers when present.
 *
 * Delegates [StandardErrorResponse] projection to [flagErrorLink] (bound to
 * `DefaultFlagAccessErrorHandlerLink` in `di/SharedCoreModule.kt`) so `:shared-domain` is never
 * imported outside the Koin composition root.
 */
class FlagAccessErrorHandler(
    private val flagErrorLink: ErrorHandlerChainLink<ErrorHandlingContext, StandardErrorResponse>? = null,
) : ErrorHandlerChainLink<ErrorHandlingContext, ErrorHandlingOutcome>() {
    override fun tryHandle(
        cause: Throwable,
        context: ErrorHandlingContext,
    ): ErrorHandlingOutcome? {
        if (cause !is FlagAccessException) return null

        val body =
            flagErrorLink?.handle(cause, context)
                ?: cause.toStandardErrorResponse(requestId = context.requestId)

        val (httpStatus, severity) =
            when (cause.error) {
                is FlagAccessError.Unauthorized -> 401 to ErrorLogSeverity.WARN
                is FlagAccessError.Ineligible -> 403 to ErrorLogSeverity.WARN
                is FlagAccessError.Offline -> 503 to ErrorLogSeverity.WARN
                is FlagAccessError.Timeout -> 504 to ErrorLogSeverity.WARN
                is FlagAccessError.ProviderUnavailable -> 503 to ErrorLogSeverity.ERROR
            }

        val headers =
            body.retryAfterSeconds?.let { seconds ->
                mapOf(ApiHeaders.RETRY_AFTER to seconds.toString())
            } ?: emptyMap()

        return ErrorHandlingOutcome.HttpError(
            httpStatus = httpStatus,
            body = body,
            logSeverity = severity,
            headers = headers,
        )
    }
}
