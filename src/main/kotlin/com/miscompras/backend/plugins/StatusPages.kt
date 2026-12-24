package com.miscompras.backend.plugins

import com.miscompras.core.models.ApiErrorResponse
import com.miscompras.core.models.DomainException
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
        exception<DomainException> { call, cause ->
            val status = HttpStatusCode.fromValue(cause.httpStatus)
            call.respondError(
                status = status,
                code = cause.code,
                message = cause.message ?: "Domain validation error",
            )
        }

        exception<SerializationException> { call, _ ->
            call.respondError(
                status = HttpStatusCode.BadRequest,
                code = "INVALID_PAYLOAD",
                message = "Malformed JSON payload.",
            )
        }

        exception<BadRequestException> { call, _ ->
            call.respondError(
                status = HttpStatusCode.BadRequest,
                code = "INVALID_REQUEST",
                message = "Invalid request parameters or body.",
            )
        }

        exception<ContentTransformationException> { call, _ ->
            call.respondError(
                status = HttpStatusCode.BadRequest,
                code = "INVALID_PAYLOAD",
                message = "Unable to deserialize request body.",
            )
        }

        exception<Throwable> { call, cause ->
            logger.error("Unhandled server error [requestId={}]: {}", call.callId, cause.message, cause)
            call.respondError(
                status = HttpStatusCode.InternalServerError,
                code = "INTERNAL_ERROR",
                message = "An unexpected internal error occurred.",
            )
        }

        status(HttpStatusCode.Unauthorized) { call, status ->
            call.respondError(
                status = status,
                code = "UNAUTHORIZED",
                message = "Authentication is required or token is invalid.",
            )
        }

        status(HttpStatusCode.Forbidden) { call, status ->
            call.respondError(
                status = status,
                code = "FORBIDDEN",
                message = "You do not have permission to access this resource.",
            )
        }

        status(HttpStatusCode.TooManyRequests) { call, status ->
            call.respondError(
                status = status,
                code = "RATE_LIMIT_EXCEEDED",
                message = "Too many requests. Please retry later.",
            )
        }

        status(HttpStatusCode.InternalServerError) { call, status ->
            call.respondError(
                status = status,
                code = "INTERNAL_ERROR",
                message = "An unexpected internal error occurred.",
            )
        }
    }
}

private suspend fun ApplicationCall.respondError(
    status: HttpStatusCode,
    code: String,
    message: String,
) {
    respond(
        status = status,
        message =
            ApiErrorResponse(
                code = code,
                message = message,
                requestId = callId,
            ),
    )
}
