package com.miscompras.backend.plugins

import com.miscompras.backend.contracts.common.AppError
import com.miscompras.backend.contracts.common.BackendDomainException
import com.miscompras.backend.errors.ErrorHandlingContext
import com.miscompras.backend.errors.ErrorHandlingOutcome
import com.miscompras.backend.errors.ErrorLogSeverity
import com.miscompras.core.contracts.ApiHeaders
import com.miscompras.core.contracts.ErrorHandlerChainLink
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.plugins.callid.callId
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.response.header
import io.ktor.server.response.respond
import kotlinx.coroutines.CancellationException
import org.slf4j.Logger
import org.slf4j.LoggerFactory

private const val DEFAULT_RETRY_AFTER_SECONDS = 60L

fun Application.configureStatusPages(errorHandlerChain: ErrorHandlerChainLink<ErrorHandlingContext, ErrorHandlingOutcome>) {
    val logger = LoggerFactory.getLogger("StatusPages")

    install(StatusPages) {
        exception<Throwable> { call, cause ->
            if (cause is CancellationException) {
                throw cause
            }
            call.handleWithChain(errorHandlerChain, logger, cause)
        }

        status(HttpStatusCode.Unauthorized) { call, _ ->
            if (call.attributes.getOrNull(AuthChallengeHandledKey) == true) return@status
            call.handleAppError(errorHandlerChain, logger, AppError.Unauthorized())
        }

        status(HttpStatusCode.Forbidden) { call, _ ->
            call.handleAppError(errorHandlerChain, logger, AppError.Forbidden())
        }

        status(HttpStatusCode.NotFound) { call, _ ->
            call.handleAppError(errorHandlerChain, logger, AppError.NotFound("The requested resource was not found."))
        }

        status(HttpStatusCode.MethodNotAllowed) { call, _ ->
            call.handleAppError(errorHandlerChain, logger, AppError.MethodNotAllowed())
        }

        status(HttpStatusCode.TooManyRequests) { call, _ ->
            val existingRetryAfter = call.response.headers[ApiHeaders.RETRY_AFTER]
            val retryAfterSeconds =
                if (existingRetryAfter.isNullOrBlank()) {
                    call.response.headers["X-RateLimit-Reset"]
                        ?.toLongOrNull()
                        ?.let { resetEpoch -> (resetEpoch - (System.currentTimeMillis() / 1_000L)).coerceAtLeast(1L) }
                        ?: DEFAULT_RETRY_AFTER_SECONDS
                } else {
                    existingRetryAfter.toLongOrNull()?.coerceAtLeast(1L) ?: DEFAULT_RETRY_AFTER_SECONDS
                }
            call.handleAppError(
                errorHandlerChain,
                logger,
                AppError.RateLimited(details = mapOf("retryAfterSeconds" to retryAfterSeconds.toString())),
            )
        }

        status(HttpStatusCode.InternalServerError) { call, _ ->
            call.handleWithChain(errorHandlerChain, logger, IllegalStateException("Internal server error"))
        }
    }
}

private suspend fun ApplicationCall.handleAppError(
    errorHandlerChain: ErrorHandlerChainLink<ErrorHandlingContext, ErrorHandlingOutcome>,
    logger: Logger,
    appError: AppError,
) {
    val domainEx =
        BackendDomainException(
            errorCode = appError.errorCode,
            httpStatus = appError.httpStatus,
            message = appError.message,
            retryable = appError.retryable,
            details = appError.details,
        )
    handleWithChain(errorHandlerChain, logger, domainEx)
}

private suspend fun ApplicationCall.handleWithChain(
    errorHandlerChain: ErrorHandlerChainLink<ErrorHandlingContext, ErrorHandlingOutcome>,
    logger: Logger,
    cause: Throwable,
) {
    val context =
        ErrorHandlingContext(
            requestId = callId,
            method = request.httpMethod.value,
            path = request.path(),
        )
    val outcome =
        errorHandlerChain.handle(cause, context)
            ?: ErrorHandlingOutcome.HttpError(
                httpStatus = 500,
                body =
                    com.miscompras.core.contracts.StandardErrorResponse(
                        code = com.miscompras.core.contracts.StandardErrorCodes.INTERNAL_ERROR,
                        category = com.miscompras.core.contracts.ErrorCategory.INTERNAL,
                        message = "An unexpected internal error occurred.",
                        requestId = context.requestId,
                    ),
                logSeverity = ErrorLogSeverity.ERROR,
            )
    when (outcome) {
        ErrorHandlingOutcome.SilentDisconnect -> {
            logger.debug(
                "SSE client disconnected cleanly [requestId={}, method={}, path={}]",
                context.requestId,
                context.method,
                context.path,
            )
        }

        is ErrorHandlingOutcome.HttpError -> {
            logHttpError(logger, outcome, context, cause)
            outcome.headers.forEach { (name, value) ->
                if (response.headers[name].isNullOrBlank()) {
                    response.header(name, value)
                }
            }
            respond(
                status = HttpStatusCode.fromValue(outcome.httpStatus),
                message = outcome.body,
            )
        }
    }
}

private fun logHttpError(
    logger: Logger,
    outcome: ErrorHandlingOutcome.HttpError,
    context: ErrorHandlingContext,
    cause: Throwable,
) {
    val errorType = cause.javaClass.simpleName.ifBlank { "Throwable" }
    val origin = extractOrigin(cause)
    val safeMessage =
        outcome.body.message
            .replace('\n', ' ')
            .replace('\r', ' ')
            .take(MAX_LOG_MESSAGE_LENGTH)
    val msg =
        "Handled HTTP error [requestId={}, status={}, code={}, category={}, errorType={}, origin={}, method={}, path={}, message={}]"
    when (outcome.logSeverity) {
        ErrorLogSeverity.DEBUG ->
            logger.debug(
                msg,
                context.requestId,
                outcome.httpStatus,
                outcome.body.code,
                outcome.body.category,
                errorType,
                origin,
                context.method,
                context.path,
                safeMessage,
            )

        ErrorLogSeverity.INFO ->
            logger.info(
                msg,
                context.requestId,
                outcome.httpStatus,
                outcome.body.code,
                outcome.body.category,
                errorType,
                origin,
                context.method,
                context.path,
                safeMessage,
            )

        ErrorLogSeverity.WARN ->
            logger.warn(
                msg,
                context.requestId,
                outcome.httpStatus,
                outcome.body.code,
                outcome.body.category,
                errorType,
                origin,
                context.method,
                context.path,
                safeMessage,
            )

        ErrorLogSeverity.ERROR ->
            logger.error(
                msg,
                context.requestId,
                outcome.httpStatus,
                outcome.body.code,
                outcome.body.category,
                errorType,
                origin,
                context.method,
                context.path,
                safeMessage,
                cause,
            )
    }
}

private fun extractOrigin(cause: Throwable): String {
    val frame =
        cause.stackTrace.firstOrNull { it.className.startsWith(BACKEND_PACKAGE_PREFIX) }
            ?: return "unknown"
    val simpleClass = frame.className.substringAfterLast('.')
    return "$simpleClass.${frame.methodName}:${frame.lineNumber}"
}

private const val BACKEND_PACKAGE_PREFIX = "com.miscompras.backend."
private const val MAX_LOG_MESSAGE_LENGTH = 256
