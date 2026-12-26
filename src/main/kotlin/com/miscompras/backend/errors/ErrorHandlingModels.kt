package com.miscompras.backend.errors

import com.miscompras.core.contracts.StandardErrorResponse

/**
 * Log severity associated with a handled error outcome in [StatusPages].
 */
enum class ErrorLogSeverity {
    DEBUG,
    INFO,
    WARN,
    ERROR,
}

/**
 * Request metadata passed through the error-handling Chain of Responsibility.
 * Never carries secrets, headers, or encrypted payloads.
 */
data class ErrorHandlingContext(
    val requestId: String?,
    val method: String? = null,
    val path: String? = null,
)

/**
 * Result produced by a link in the BFF error-handling chain.
 */
sealed interface ErrorHandlingOutcome {
    data class HttpError(
        val httpStatus: Int,
        val body: StandardErrorResponse,
        val logSeverity: ErrorLogSeverity,
        val headers: Map<String, String> = emptyMap(),
    ) : ErrorHandlingOutcome

    data object SilentDisconnect : ErrorHandlingOutcome
}
