package com.miscompras.backend.plugins

import com.miscompras.backend.contracts.common.AppError
import com.miscompras.backend.contracts.common.BackendDomainException
import com.miscompras.core.contracts.ApiErrorCode
import com.miscompras.core.contracts.ApiErrorResponse
import com.miscompras.core.contracts.ApiHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.ContentTransformationException
import io.ktor.server.plugins.callid.callId
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.response.header
import io.ktor.server.response.respond
import kotlinx.serialization.SerializationException
import org.jetbrains.exposed.v1.exceptions.ExposedSQLException
import org.slf4j.LoggerFactory
import java.sql.SQLException

private const val DEFAULT_RETRY_AFTER_SECONDS = 60L

fun Application.configureStatusPages() {
    val logger = LoggerFactory.getLogger("StatusPages")

    install(StatusPages) {
        exception<BackendDomainException> { call, cause ->
            if (cause.errorCode == ApiErrorCode.RATE_LIMIT_EXCEEDED || cause.errorCode == ApiErrorCode.IDEMPOTENCY_IN_PROGRESS) {
                val retryAfter = cause.details["retryAfterSeconds"]
                if (!retryAfter.isNullOrBlank() && call.response.headers[ApiHeaders.RETRY_AFTER].isNullOrBlank()) {
                    call.response.header(ApiHeaders.RETRY_AFTER, retryAfter)
                }
            }
            val status = HttpStatusCode.fromValue(cause.httpStatus)
            call.respondError(
                status = status,
                code = cause.errorCode,
                message = cause.message,
                retryable = cause.retryable,
                extraDetails = cause.details,
            )
        }

        exception<SerializationException> { call, _ ->
            call.respondAppError(AppError.InvalidPayload("Malformed JSON payload."))
        }

        exception<BadRequestException> { call, _ ->
            call.respondAppError(AppError.InvalidPayload("Invalid request parameters or body."))
        }

        exception<ContentTransformationException> { call, _ ->
            call.respondAppError(AppError.InvalidPayload("Unable to deserialize request body."))
        }

        exception<ExposedSQLException> { call, cause ->
            logger.error(
                "Database exception handled [requestId={}, sqlState={}, errorCode={}]",
                call.callId,
                cause.sqlState,
                cause.errorCode,
            )
            call.respondError(
                status = HttpStatusCode.InternalServerError,
                code = ApiErrorCode.INTERNAL_ERROR,
                message = "An unexpected internal error occurred.",
                retryable = false,
            )
        }

        exception<SQLException> { call, cause ->
            logger.error(
                "SQL exception handled [requestId={}, sqlState={}, errorCode={}]",
                call.callId,
                cause.sqlState,
                cause.errorCode,
            )
            call.respondError(
                status = HttpStatusCode.InternalServerError,
                code = ApiErrorCode.INTERNAL_ERROR,
                message = "An unexpected internal error occurred.",
                retryable = false,
            )
        }

        exception<Throwable> { call, cause ->
            logger.error("Unhandled server error [requestId={}]: {}", call.callId, cause.message, cause)
            call.respondError(
                status = HttpStatusCode.InternalServerError,
                code = ApiErrorCode.INTERNAL_ERROR,
                message = "An unexpected internal error occurred.",
                retryable = true,
            )
        }

        status(HttpStatusCode.Unauthorized) { call, _ ->
            call.respondAppError(AppError.Unauthorized())
        }

        status(HttpStatusCode.Forbidden) { call, _ ->
            call.respondAppError(AppError.Forbidden())
        }

        status(HttpStatusCode.NotFound) { call, _ ->
            call.respondAppError(AppError.NotFound("The requested resource was not found."))
        }

        status(HttpStatusCode.MethodNotAllowed) { call, _ ->
            call.respondAppError(AppError.MethodNotAllowed())
        }

        status(HttpStatusCode.TooManyRequests) { call, _ ->
            val existingRetryAfter = call.response.headers[ApiHeaders.RETRY_AFTER]
            val retryAfterSeconds =
                if (existingRetryAfter.isNullOrBlank()) {
                    val computed =
                        call.response.headers["X-RateLimit-Reset"]
                            ?.toLongOrNull()
                            ?.let { resetEpoch -> (resetEpoch - (System.currentTimeMillis() / 1_000L)).coerceAtLeast(1L) }
                            ?: DEFAULT_RETRY_AFTER_SECONDS
                    call.response.header(ApiHeaders.RETRY_AFTER, computed.toString())
                    computed.toString()
                } else {
                    existingRetryAfter
                }
            call.respondAppError(
                AppError.RateLimited(
                    details = mapOf("retryAfterSeconds" to retryAfterSeconds),
                ),
            )
        }

        status(HttpStatusCode.InternalServerError) { call, status ->
            call.respondError(
                status = status,
                code = ApiErrorCode.INTERNAL_ERROR,
                message = "An unexpected internal error occurred.",
                retryable = true,
            )
        }
    }
}

private suspend fun ApplicationCall.respondAppError(error: AppError) {
    respond(
        status = HttpStatusCode.fromValue(error.httpStatus),
        message = error.toApiErrorResponse(requestId = callId),
    )
}

private suspend fun ApplicationCall.respondError(
    status: HttpStatusCode,
    code: ApiErrorCode,
    message: String,
    retryable: Boolean = false,
    extraDetails: Map<String, String> = emptyMap(),
) {
    val details =
        buildMap {
            putAll(extraDetails)
            callId?.let { put("requestId", it) }
        }
    respond(
        status = status,
        message =
            ApiErrorResponse(
                errorCode = code,
                message = message,
                retryable = retryable,
                details = details,
            ),
    )
}
