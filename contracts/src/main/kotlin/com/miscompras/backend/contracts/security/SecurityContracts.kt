package com.miscompras.backend.contracts.security

import com.miscompras.backend.contracts.common.AppError

/**
 * Authenticated identity extracted from a validated access token.
 *
 * Zero-Knowledge rule: carries only minimal identity claims (no PII and no room data).
 */
data class AuthenticatedPrincipalPayload(
    val userId: String,
    val tokenId: String,
    val tokenType: String = TOKEN_TYPE_ACCESS,
    val issuedAtEpochSeconds: Long? = null,
    val expiresAtEpochSeconds: Long? = null,
) {
    /** Alias matching JWT `sub` claim semantics. */
    val subject: String
        get() = userId

    init {
        require(userId.isNotBlank()) { "AuthenticatedPrincipalPayload userId must not be blank." }
        require(tokenId.isNotBlank()) { "AuthenticatedPrincipalPayload tokenId must not be blank." }
        require(tokenType.isNotBlank()) { "AuthenticatedPrincipalPayload tokenType must not be blank." }
    }

    companion object {
        const val TOKEN_TYPE_ACCESS: String = "access"
        const val CLAIM_TOKEN_TYPE: String = "typ"
    }
}

/**
 * Library-agnostic outcome of verifying a bearer token, mapped to typed [AppError] on failure
 * without leaking internal JWT parser or signature diagnostics.
 */
sealed interface TokenVerificationResult {
    data class Valid(
        val principal: AuthenticatedPrincipalPayload,
    ) : TokenVerificationResult

    data class Expired(
        val error: AppError.Unauthorized =
            AppError.Unauthorized(
                message = "Authentication token has expired.",
                details = mapOf("reason" to "token_expired"),
            ),
    ) : TokenVerificationResult {
        val reason: String
            get() = error.message
    }

    data class Invalid(
        val error: AppError.Unauthorized =
            AppError.Unauthorized(
                message = "Authentication token is invalid.",
                details = mapOf("reason" to "token_invalid"),
            ),
    ) : TokenVerificationResult {
        val reason: String
            get() = error.message
    }
}

/**
 * Port for issuing and verifying authentication tokens without leaking JWT/crypto library types.
 */
interface TokenService {
    val realm: String

    fun generateToken(
        userId: String,
        expiresInSeconds: Long? = null,
    ): String

    fun verifyToken(token: String): TokenVerificationResult
}
