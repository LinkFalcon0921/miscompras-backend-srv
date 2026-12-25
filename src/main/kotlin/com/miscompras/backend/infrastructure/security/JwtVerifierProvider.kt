package com.miscompras.backend.infrastructure.security

import com.auth0.jwt.interfaces.JWTVerifier
import com.miscompras.backend.contracts.config.JwtMode

/**
 * Ktor-side adapter interface bridging Auth0 [JWTVerifier] for `ktor-server-auth-jwt`
 * without leaking Auth0 or JWK library types into `:contracts`.
 */
interface JwtVerifierProvider {
    val mode: JwtMode
    val realm: String
    val audience: String

    fun verifier(): JWTVerifier
}
