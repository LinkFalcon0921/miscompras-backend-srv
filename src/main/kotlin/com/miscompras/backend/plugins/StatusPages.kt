package com.miscompras.backend.plugins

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

class DomainException(
    val errorCode: ApiErrorCode,
    val httpStatus: Int,
    override val message: String,
    val retryable: Boolean = false,
    val details: Map<String, String> = emptyMap(),
) : RuntimeException(message)

fun Application.configureStatusPages() {
    val logger = LoggerFactory.getLogger("StatusPages")

    install(StatusPages) {
        exception<DomainException> { call, cause ->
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
            call.respondError(
                status = HttpStatusCode.BadRequest,
                code = ApiErrorCode.INVALID_STATE_TRANSITION,
                message = "Malformed JSON payload.",
            )
        }

        exception<BadRequestException> { call, _ ->
            call.respondError(
                status = HttpStatusCode.BadRequest,
                code = ApiErrorCode.INVALID_STATE_TRANSITION,
                message = "Invalid request parameters or body.",
            )
        }

        exception<ContentTransformationException> { call, _ ->
            call.respondError(
                status = HttpStatusCode.BadRequest,
                code = ApiErrorCode.INVALID_STATE_TRANSITION,
                message = "Unable to deserialize request body.",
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

        status(HttpStatusCode.Unauthorized) { call, status ->
            call.respondError(
                status = status,
                code = ApiErrorCode.UNAUTHORIZED,
                message = "Authentication is required or token is invalid.",
            )
        }

        status(HttpStatusCode.Forbidden) { call, status ->
            call.respondError(
                status = status,
                code = ApiErrorCode.FORBIDDEN_NOT_OWNER,
                message = "You do not have permission to access this resource.",
            )
        }

        status(HttpStatusCode.TooManyRequests) { call, status ->
            call.respondError(
                status = status,
                code = ApiErrorCode.QUOTA_LIMIT_REACHED,
                message = "Too many requests. Please retry later.",
                retryable = true,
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
