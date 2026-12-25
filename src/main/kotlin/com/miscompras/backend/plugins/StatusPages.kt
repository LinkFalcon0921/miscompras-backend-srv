package com.miscompras.backend.plugins

import com.miscompras.backend.contracts.common.AppError
import com.miscompras.backend.contracts.common.BackendDomainException
import com.miscompras.core.contracts.ApiErrorCode
import com.miscompras.core.contracts.ApiErrorResponse
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.ContentTransformationException
import io.ktor.server.plugins.callid.callId
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.response.respond
import kotlinx.serialization.SerializationException
import org.slf4j.LoggerFactory

fun Application.configureStatusPages() {
    val logger = LoggerFactory.getLogger("StatusPages")

    install(StatusPages) {
        exception<BackendDomainException> { call, cause ->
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

        status(HttpStatusCode.TooManyRequests) { call, _ ->
            call.respondAppError(AppError.RateLimited())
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
