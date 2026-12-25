package com.miscompras.backend.plugins

import com.auth0.jwt.interfaces.DecodedJWT
import com.auth0.jwt.interfaces.Payload
import com.miscompras.backend.contracts.common.AppError
import com.miscompras.backend.contracts.config.JwtMode
import com.miscompras.backend.contracts.security.AuthenticatedPrincipalPayload
import com.miscompras.backend.infrastructure.security.DefaultJwtTokenService
import com.miscompras.backend.infrastructure.security.JwtVerifierProvider
import com.miscompras.core.contracts.ApiHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.jwt.jwt
import io.ktor.server.plugins.callid.callId
import io.ktor.server.response.respond
import java.security.MessageDigest

const val AUTH_JWT = "auth-jwt"

private val DISALLOWED_JWKS_PAYLOAD_TYPES = setOf("refresh", "id")
private val ALLOWED_JWKS_PAYLOAD_TYPES = setOf("bearer", "access")

/**
 * Authenticated Ktor principal extracted from a verified access JWT.
 */
data class AuthenticatedUserPrincipal(
    val userId: String,
    val tokenId: String,
) {
    val subject: String
        get() = userId
}

fun Application.configureSecurity(jwtVerifierProvider: JwtVerifierProvider) {
    install(Authentication) {
        jwt(AUTH_JWT) {
            realm = jwtVerifierProvider.realm
            verifier(jwtVerifierProvider.verifier())
            validate { credential ->
                val principal =
                    when (jwtVerifierProvider.mode) {
                        JwtMode.HMAC ->
                            extractHmacPrincipalPayload(
                                payload = credential.payload,
                                expectedAudience = jwtVerifierProvider.audience,
                            )

                        JwtMode.JWKS ->
                            extractJwksPrincipalPayload(
                                payload = credential.payload,
                                expectedAudience = jwtVerifierProvider.audience,
                                rawAuthorizationHeader = request.headers[ApiHeaders.AUTHORIZATION],
                            )
                    }

                principal?.let {
                    AuthenticatedUserPrincipal(
                        userId = it.userId,
                        tokenId = it.tokenId,
                    )
                }
            }
            challenge { _, _ ->
                val error =
                    AppError.Unauthorized(
                        message = "Missing, expired, or invalid JWT token.",
                    )
                call.respond(
                    status = HttpStatusCode.fromValue(error.httpStatus),
                    message = error.toApiErrorResponse(requestId = call.callId),
                )
            }
        }
    }
}

internal fun extractHmacPrincipalPayload(
    payload: Payload,
    expectedAudience: String,
): AuthenticatedPrincipalPayload? {
    val subject = payload.subject?.takeIf { it.isNotBlank() } ?: return null
    val tokenId = payload.id?.takeIf { it.isNotBlank() } ?: return null
    val tokenType = payload.getClaim(DefaultJwtTokenService.CLAIM_TOKEN_TYPE)?.asString()
    val hasValidAudience = payload.audience?.contains(expectedAudience) == true

    if (tokenType != AuthenticatedPrincipalPayload.TOKEN_TYPE_ACCESS || !hasValidAudience) {
        return null
    }
    return AuthenticatedPrincipalPayload(
        userId = subject,
        tokenId = tokenId,
        tokenType = tokenType,
        issuedAtEpochSeconds = payload.issuedAtAsInstant?.epochSecond,
        expiresAtEpochSeconds = payload.expiresAtAsInstant?.epochSecond,
    )
}

internal fun extractJwksPrincipalPayload(
    payload: Payload,
    expectedAudience: String,
    rawAuthorizationHeader: String?,
): AuthenticatedPrincipalPayload? {
    val subject = payload.subject?.takeIf { it.isNotBlank() } ?: return null
    val expiresAt = payload.expiresAtAsInstant ?: return null
    val hasValidAudience = payload.audience?.contains(expectedAudience) == true
    if (!hasValidAudience) return null

    // Inspect the payload `typ` claim (NOT header `decoded.type`) to support Rauthy access tokens
    // while explicitly rejecting Refresh and ID tokens.
    val rawPayloadTyp = payload.getClaim(DefaultJwtTokenService.CLAIM_TOKEN_TYPE)?.asString()?.trim()
    val normalizedPayloadTyp = rawPayloadTyp?.lowercase()?.takeIf { it.isNotEmpty() }
    if (normalizedPayloadTyp != null) {
        if (normalizedPayloadTyp in DISALLOWED_JWKS_PAYLOAD_TYPES) return null
        if (normalizedPayloadTyp !in ALLOWED_JWKS_PAYLOAD_TYPES) return null
    }

    val tokenId =
        payload.id?.takeIf { it.isNotBlank() }
            ?: deriveZeroKnowledgeJwksTokenId(
                payload = payload,
                subject = subject,
                expiresAtEpochSeconds = expiresAt.epochSecond,
                rawAuthorizationHeader = rawAuthorizationHeader,
            )

    return AuthenticatedPrincipalPayload(
        userId = subject,
        tokenId = tokenId,
        tokenType = normalizedPayloadTyp ?: AuthenticatedPrincipalPayload.TOKEN_TYPE_ACCESS,
        issuedAtEpochSeconds = payload.issuedAtAsInstant?.epochSecond,
        expiresAtEpochSeconds = expiresAt.epochSecond,
    )
}

private fun deriveZeroKnowledgeJwksTokenId(
    payload: Payload,
    subject: String,
    expiresAtEpochSeconds: Long,
    rawAuthorizationHeader: String?,
): String {
    val signature =
        (payload as? DecodedJWT)?.signature?.takeIf { it.isNotBlank() }
            ?: extractBearerSignatureSegment(rawAuthorizationHeader)
    val seed =
        signature
            ?: "$subject|${payload.issuer.orEmpty()}|${payload.issuedAtAsInstant?.epochSecond ?: 0L}|$expiresAtEpochSeconds"
    return "jwks:${sha256Hex(seed).take(16)}"
}

private fun extractBearerSignatureSegment(rawAuthorizationHeader: String?): String? {
    val trimmed = rawAuthorizationHeader?.trim() ?: return null
    if (!trimmed.startsWith("Bearer ", ignoreCase = true)) return null
    val token = trimmed.substringAfter(' ').trim()
    val parts = token.split('.')
    return parts.getOrNull(2)?.takeIf { it.isNotBlank() }
}

private fun sha256Hex(input: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
    return digest.joinToString(separator = "") { byte -> "%02x".format(byte) }
}
