package com.miscompras.backend.errors

import com.miscompras.core.contracts.ErrorHandlerChainLink
import com.miscompras.core.contracts.StandardErrorResponse

/**
 * Factory port that assembles the ordered BFF error-handling Chain of Responsibility.
 */
interface ErrorHandlerChainFactory {
    fun create(): ErrorHandlerChainLink<ErrorHandlingContext, ErrorHandlingOutcome>
}

/**
 * Default assembler linking specialized error handlers from most specific to the guaranteed
 * [DefaultFallbackErrorHandler] terminal link.
 */
class DefaultErrorHandlerChainFactory(
    private val flagErrorLink: ErrorHandlerChainLink<ErrorHandlingContext, StandardErrorResponse>? = null,
) : ErrorHandlerChainFactory {
    override fun create(): ErrorHandlerChainLink<ErrorHandlingContext, ErrorHandlingOutcome> =
        ErrorHandlerChainLink.link(
            SseClientDisconnectErrorHandler(),
            FlagAccessErrorHandler(flagErrorLink),
            RateLimitErrorHandler(),
            AuthErrorHandler(),
            ValidationErrorHandler(),
            ConflictErrorHandler(),
            NotFoundErrorHandler(),
            SqlPersistenceErrorHandler(),
            DependencyErrorHandler(),
            DefaultFallbackErrorHandler(),
        )
}
