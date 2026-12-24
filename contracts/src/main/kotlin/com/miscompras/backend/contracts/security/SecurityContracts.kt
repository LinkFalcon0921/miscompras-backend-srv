package com.miscompras.backend.contracts.security

/**
 * Authenticated identity extracted from a validated access token.
 */
data class AuthenticatedPrincipalPayload(
    val subject: String,
    val roomId: String? = null,
) {
    init {
        require(subject.isNotBlank()) { "AuthenticatedPrincipalPayload subject must not be blank." }
    }
}

/**
 * Library-agnostic outcome of verifying a bearer token.
 */
sealed interface TokenVerificationResult {
    data class Valid(
        val principal: AuthenticatedPrincipalPayload,
    ) : TokenVerificationResult

    data class Expired(
        val reason: String = "Token has expired.",
    ) : TokenVerificationResult

    data class Invalid(
        val reason: String = "Token is malformed or signature verification failed.",
    ) : TokenVerificationResult
}

/**
 * Port for issuing and verifying authentication tokens without leaking JWT/crypto library types.
 */
interface TokenService {
    val realm: String

    fun generateToken(
        subject: String,
        roomId: String? = null,
        expiresInSeconds: Long? = null,
    ): String

    fun verifyToken(token: String): TokenVerificationResult
}
