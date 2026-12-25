package com.miscompras.backend.infrastructure.security

import com.auth0.jwt.interfaces.JWTVerifier

/**
 * Ktor-side adapter interface bridging Auth0 [JWTVerifier] for `ktor-server-auth-jwt`
 * without leaking Auth0 types into `:contracts`.
 */
interface JwtVerifierProvider {
    val realm: String
    val audience: String

    fun verifier(): JWTVerifier
}
