package com.miscompras.backend.errors

import com.miscompras.core.contracts.ErrorHandlerChainLink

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
class DefaultErrorHandlerChainFactory : ErrorHandlerChainFactory {
    override fun create(): ErrorHandlerChainLink<ErrorHandlingContext, ErrorHandlingOutcome> =
        ErrorHandlerChainLink.link(
            SseClientDisconnectErrorHandler(),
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
