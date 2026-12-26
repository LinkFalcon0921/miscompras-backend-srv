package com.miscompras.backend.routes

import com.miscompras.backend.contracts.common.AppError
import com.miscompras.backend.contracts.common.BackendDomainException
import com.miscompras.backend.contracts.domain.IdempotencyCoordinator
import com.miscompras.backend.contracts.domain.IdempotentResponse
import com.miscompras.backend.plugins.AuthenticatedUserPrincipal
import com.miscompras.core.contracts.ApiErrorCode
import com.miscompras.core.contracts.ApiHeaders
import com.miscompras.core.contracts.ApiQueryParams
import com.miscompras.core.models.MemberPaymentStatus
import com.miscompras.core.models.ValidationViolation
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.principal
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.request.receiveText
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal const val MAX_IDEMPOTENCY_KEY_LENGTH = 128
internal const val DEFAULT_BODY_JSON_OVERHEAD_BYTES = 16_384
internal const val INVITE_CREATE_IDEMPOTENCY_TTL_SECONDS = 90L

/**
 * Validates and extracts `Idempotency-Key` before reading the request body or touching Valkey.
 */
internal fun ApplicationCall.requireValidIdempotencyKey(): String {
    val raw = request.headers[ApiHeaders.IDEMPOTENCY_KEY]
    val key = raw?.trim().orEmpty()
    if (key.isEmpty()) {
        throw validationError(
            field = ApiHeaders.IDEMPOTENCY_KEY,
            code = "MISSING_IDEMPOTENCY_KEY",
            message = "Header '${ApiHeaders.IDEMPOTENCY_KEY}' is required for mutating requests.",
        )
    }
    if (key.length > MAX_IDEMPOTENCY_KEY_LENGTH || key.any { it.isISOControl() }) {
        throw validationError(
            field = ApiHeaders.IDEMPOTENCY_KEY,
            code = "INVALID_IDEMPOTENCY_KEY",
            message = "Header '${ApiHeaders.IDEMPOTENCY_KEY}' must be <= $MAX_IDEMPOTENCY_KEY_LENGTH printable characters.",
        )
    }
    return key
}

/**
 * Builds a canonical route key combining HTTP method, concrete resolved path (with actual IDs),
 * and lexicographically sorted query parameters so query-driven mutations (such as `DELETE`
 * with `expectedVersion`) produce distinct idempotency hashes.
 */
internal fun ApplicationCall.canonicalIdempotencyRouteKey(): String {
    val method = request.httpMethod.value.uppercase()
    val resolvedPath = request.path()
    val canonicalQuery =
        request.queryParameters
            .entries()
            .flatMap { (key, values) -> values.map { value -> key to value } }
            .sortedWith(compareBy<Pair<String, String>>({ it.first }, { it.second }))
            .joinToString(separator = "&") { (key, value) -> "$key=$value" }

    return if (canonicalQuery.isNotEmpty()) {
        "$method $resolvedPath?$canonicalQuery"
    } else {
        "$method $resolvedPath"
    }
}

internal fun ApplicationCall.requireAuthenticatedPrincipal(): AuthenticatedUserPrincipal =
    principal<AuthenticatedUserPrincipal>()
        ?: throw BackendDomainException(AppError.Unauthorized())

internal suspend fun ApplicationCall.receiveRawBodyBounded(maxBodyBytes: Int): String {
    val declaredLength = request.headers[HttpHeaders.ContentLength]?.toLongOrNull()
    if (declaredLength != null && declaredLength > maxBodyBytes.toLong()) {
        throw BackendDomainException(
            AppError.InvalidEnvelope(
                errorCode = ApiErrorCode.PAYLOAD_BYTE_LIMIT_EXCEEDED,
                message = "Request body exceeds maximum allowed byte size.",
            ),
        )
    }
    val rawBody = receiveText()
    if (rawBody.toByteArray(Charsets.UTF_8).size > maxBodyBytes) {
        throw BackendDomainException(
            AppError.InvalidEnvelope(
                errorCode = ApiErrorCode.PAYLOAD_BYTE_LIMIT_EXCEEDED,
                message = "Request body exceeds maximum allowed byte size.",
            ),
        )
    }
    return rawBody
}

internal inline fun <reified Req> decodeJsonBody(
    rawBody: String,
    json: Json,
): Req {
    if (rawBody.isBlank()) {
        throw BackendDomainException(AppError.InvalidPayload("Request body must not be empty."))
    }
    return try {
        json.decodeFromString<Req>(rawBody)
    } catch (_: SerializationException) {
        throw BackendDomainException(AppError.InvalidPayload("Malformed JSON payload."))
    } catch (_: IllegalArgumentException) {
        throw BackendDomainException(AppError.InvalidPayload("Invalid JSON payload."))
    }
}

internal suspend inline fun <reified Req, reified Res> ApplicationCall.executeIdempotentJson(
    coordinator: IdempotencyCoordinator,
    json: Json,
    maxBodyBytes: Int,
    status: HttpStatusCode = HttpStatusCode.OK,
    completedTtlSecondsOverride: Long? = null,
    crossinline validateRequest: (Req) -> Unit = {},
    crossinline handler: suspend (AuthenticatedUserPrincipal, Req) -> Res,
) {
    val principal = requireAuthenticatedPrincipal()
    val idempotencyKey = requireValidIdempotencyKey()
    val rawBody = receiveRawBodyBounded(maxBodyBytes)
    val requestDto = decodeJsonBody<Req>(rawBody, json)
    validateRequest(requestDto)

    val result =
        coordinator.execute(
            idempotencyKey = idempotencyKey,
            actorId = principal.userId,
            routeKey = canonicalIdempotencyRouteKey(),
            rawRequestBody = rawBody,
            completedTtlSecondsOverride = completedTtlSecondsOverride,
        ) {
            val responseDto = handler(principal, requestDto)
            IdempotentResponse(
                status = status.value,
                bodyJson = json.encodeToString(responseDto),
            )
        }
    respondIdempotent(result)
}

internal suspend inline fun <reified Res> ApplicationCall.executeIdempotentNoBody(
    coordinator: IdempotencyCoordinator,
    json: Json,
    status: HttpStatusCode = HttpStatusCode.OK,
    completedTtlSecondsOverride: Long? = null,
    crossinline handler: suspend (AuthenticatedUserPrincipal) -> Res,
) {
    val principal = requireAuthenticatedPrincipal()
    val idempotencyKey = requireValidIdempotencyKey()
    val result =
        coordinator.execute(
            idempotencyKey = idempotencyKey,
            actorId = principal.userId,
            routeKey = canonicalIdempotencyRouteKey(),
            rawRequestBody = "",
            completedTtlSecondsOverride = completedTtlSecondsOverride,
        ) {
            val responseDto = handler(principal)
            IdempotentResponse(
                status = status.value,
                bodyJson = json.encodeToString(responseDto),
            )
        }
    respondIdempotent(result)
}

internal suspend fun ApplicationCall.executeIdempotentNoContent(
    coordinator: IdempotencyCoordinator,
    completedTtlSecondsOverride: Long? = null,
    handler: suspend (AuthenticatedUserPrincipal) -> Unit,
) {
    val principal = requireAuthenticatedPrincipal()
    val idempotencyKey = requireValidIdempotencyKey()
    val result =
        coordinator.execute(
            idempotencyKey = idempotencyKey,
            actorId = principal.userId,
            routeKey = canonicalIdempotencyRouteKey(),
            rawRequestBody = "",
            completedTtlSecondsOverride = completedTtlSecondsOverride,
        ) {
            handler(principal)
            IdempotentResponse(
                status = HttpStatusCode.NoContent.value,
                bodyJson = "",
            )
        }
    respondIdempotent(result)
}

internal suspend fun ApplicationCall.respondIdempotent(result: IdempotentResponse) {
    if (result.replayed) {
        response.header(ApiHeaders.IDEMPOTENCY_REPLAYED, "true")
    }
    if (result.status == HttpStatusCode.NoContent.value) {
        respond(HttpStatusCode.NoContent)
    } else {
        respondText(
            text = result.bodyJson,
            contentType = ContentType.Application.Json,
            status = HttpStatusCode.fromValue(result.status),
        )
    }
}

internal fun ApplicationCall.requirePathParam(name: String): String {
    val value = parameters[name]?.trim().orEmpty()
    if (value.isEmpty()) {
        throw validationError(
            field = name,
            code = "MISSING_PATH_PARAM",
            message = "Path parameter '$name' must not be blank.",
        )
    }
    return value
}

internal fun ApplicationCall.requireExpectedVersionQuery(): Long {
    val raw = request.queryParameters[ApiQueryParams.EXPECTED_VERSION]?.trim()
    if (raw.isNullOrEmpty()) {
        throw validationError(
            field = ApiQueryParams.EXPECTED_VERSION,
            code = "MISSING_QUERY_PARAM",
            message = "Query parameter '${ApiQueryParams.EXPECTED_VERSION}' is required and must be >= 1.",
        )
    }
    val parsed = raw.toLongOrNull()
    if (parsed == null || parsed < 1L) {
        throw validationError(
            field = ApiQueryParams.EXPECTED_VERSION,
            code = "INVALID_EXPECTED_VERSION",
            message = "Query parameter '${ApiQueryParams.EXPECTED_VERSION}' must be an integer >= 1.",
        )
    }
    return parsed
}

internal fun requirePositiveExpectedVersion(
    expectedVersion: Long,
    field: String = ApiQueryParams.EXPECTED_VERSION,
) {
    if (expectedVersion < 1L) {
        throw validationError(
            field = field,
            code = "INVALID_EXPECTED_VERSION",
            message = "Field '$field' must be >= 1.",
        )
    }
}

internal fun ApplicationCall.parseStrictBooleanQuery(
    name: String,
    default: Boolean = false,
): Boolean {
    val raw = request.queryParameters[name]?.trim() ?: return default
    return when (raw.lowercase()) {
        "true" -> true
        "false" -> false
        else ->
            throw validationError(
                field = name,
                code = "INVALID_BOOLEAN",
                message = "Query parameter '$name' must be strictly 'true' or 'false'.",
            )
    }
}

internal fun ApplicationCall.parseOptionalNonNegativeLongQuery(
    name: String,
    default: Long,
): Long {
    val raw = request.queryParameters[name]?.trim() ?: return default
    val parsed = raw.toLongOrNull()
    if (parsed == null || parsed < 0L) {
        throw validationError(
            field = name,
            code = "INVALID_NON_NEGATIVE_LONG",
            message = "Query parameter '$name' must be a non-negative integer.",
        )
    }
    return parsed
}

internal fun ApplicationCall.parseOptionalIntInRangeQuery(
    name: String,
    min: Int,
    max: Int,
    default: Int,
): Int {
    val raw = request.queryParameters[name]?.trim() ?: return default
    val parsed = raw.toIntOrNull()
    if (parsed == null || parsed !in min..max) {
        throw validationError(
            field = name,
            code = "OUT_OF_RANGE",
            message = "Query parameter '$name' must be an integer between $min and $max.",
        )
    }
    return parsed
}

internal fun ApplicationCall.parseOptionalPaymentStatusQuery(): MemberPaymentStatus? {
    val raw = request.queryParameters[ApiQueryParams.PAYMENT_STATUS]?.trim() ?: return null
    if (raw.isEmpty()) {
        throw validationError(
            field = ApiQueryParams.PAYMENT_STATUS,
            code = "INVALID_PAYMENT_STATUS",
            message = "Query parameter '${ApiQueryParams.PAYMENT_STATUS}' must not be blank.",
        )
    }
    return MemberPaymentStatus.entries.firstOrNull { it.name.equals(raw, ignoreCase = true) }
        ?: throw validationError(
            field = ApiQueryParams.PAYMENT_STATUS,
            code = "INVALID_PAYMENT_STATUS",
            message = "Invalid '${ApiQueryParams.PAYMENT_STATUS}' value.",
        )
}

internal fun validationError(
    field: String,
    code: String,
    message: String,
): BackendDomainException =
    BackendDomainException(
        AppError.Validation(
            violations =
                listOf(
                    ValidationViolation(
                        field = field,
                        code = code,
                        message = message,
                    ),
                ),
            message = message,
        ),
    )
