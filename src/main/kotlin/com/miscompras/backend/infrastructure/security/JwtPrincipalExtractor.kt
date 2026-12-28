package com.miscompras.backend.infrastructure.security

import com.auth0.jwt.JWT
import com.auth0.jwt.interfaces.DecodedJWT
import com.auth0.jwt.interfaces.Payload
import com.miscompras.backend.contracts.auth.AuthSessionResponse
import com.miscompras.backend.contracts.security.AuthenticatedPrincipalPayload
import java.security.MessageDigest

private val DISALLOWED_JWKS_PAYLOAD_TYPES = setOf("refresh", "id")
private val ALLOWED_JWKS_PAYLOAD_TYPES = setOf("bearer", "access")

/**
 * Extracts and validates [AuthenticatedPrincipalPayload] from an HMAC-SHA256 JWT [Payload].
 */
internal fun extractHmacPrincipalPayload(
    payload: Payload,
    expectedAudience: String,
): AuthenticatedPrincipalPayload? {
    val subject = payload.subject?.takeIf { it.isNotBlank() } ?: return null
    val tokenId = payload.id?.takeIf { it.isNotBlank() } ?: return null
    val tokenType = payload.getClaim(AuthenticatedPrincipalPayload.CLAIM_TOKEN_TYPE)?.asString()
    val hasValidAudience = payload.audience?.contains(expectedAudience) == true

    if (tokenType != AuthenticatedPrincipalPayload.TOKEN_TYPE_ACCESS || !hasValidAudience) {
        return null
    }
    val accountState =
        payload
            .getClaim(AuthenticatedPrincipalPayload.CLAIM_ACCOUNT_STATE)
            ?.asString()
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

    return AuthenticatedPrincipalPayload(
        userId = subject,
        tokenId = tokenId,
        tokenType = tokenType,
        issuedAtEpochSeconds = payload.issuedAtAsInstant?.epochSecond,
        expiresAtEpochSeconds = payload.expiresAtAsInstant?.epochSecond,
        accountState = accountState,
    )
}

/**
 * Inspects an already-rejected Bearer token inside Ktor's `challenge` hook to determine
 * whether the rejection was caused by an expired anonymous JWT (`ANONYMOUS_SESSION_EXPIRED`).
 * Never grants access.
 */
internal fun isExpiredAnonymousBearerToken(
    rawAuthorizationHeader: String?,
    nowEpochSeconds: Long,
): Boolean {
    val trimmed = rawAuthorizationHeader?.trim() ?: return false
    if (!trimmed.startsWith("Bearer ", ignoreCase = true)) return false
    val rawToken = trimmed.substringAfter(' ').trim()
    if (rawToken.isEmpty()) return false
    val decoded = runCatching { JWT.decode(rawToken) }.getOrNull() ?: return false
    val accountState =
        decoded
            .getClaim(AuthenticatedPrincipalPayload.CLAIM_ACCOUNT_STATE)
            ?.asString()
            ?.trim()
    val expSeconds = decoded.expiresAtAsInstant?.epochSecond ?: return false
    return accountState == AuthSessionResponse.ACCOUNT_STATE_ANONYMOUS && expSeconds <= nowEpochSeconds
}

/**
 * Extracts and validates [AuthenticatedPrincipalPayload] from an OIDC/JWKS RS256 JWT [Payload].
 */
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
    val rawPayloadTyp = payload.getClaim(AuthenticatedPrincipalPayload.CLAIM_TOKEN_TYPE)?.asString()?.trim()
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
