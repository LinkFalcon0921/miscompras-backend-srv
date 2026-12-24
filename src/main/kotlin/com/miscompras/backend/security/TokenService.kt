package com.miscompras.backend.security

import com.auth0.jwt.interfaces.JWTVerifier

data class AuthenticatedPrincipalPayload(
    val subject: String,
    val roomId: String? = null,
)

/**
 * Port for issuing and verifying JWT access tokens.
 */
interface TokenService {
    val realm: String

    fun generateToken(
        subject: String,
        roomId: String? = null,
        expiresInSeconds: Long? = null,
    ): String

    fun verifier(): JWTVerifier
}
