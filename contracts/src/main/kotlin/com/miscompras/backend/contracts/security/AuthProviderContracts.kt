package com.miscompras.backend.contracts.security

import com.miscompras.backend.contracts.health.ComponentHealth

/**
 * Supported authentication provider strategies (`0.8.1`).
 */
enum class AuthProviderKind(
    val wireName: String,
) {
    LOCAL_HMAC("local_hmac"),
    RAUTHY_JWKS("rauthy_jwks"),
    SUPABASE("supabase"),
    ;

    companion object {
        fun fromString(raw: String): AuthProviderKind =
            when (raw.trim().lowercase()) {
                "local_hmac", "hmac", "local" -> LOCAL_HMAC
                "rauthy_jwks", "rauthy", "jwks" -> RAUTHY_JWKS
                "supabase" -> SUPABASE
                else ->
                    throw IllegalArgumentException(
                        "Invalid AUTH_PROVIDER='$raw'. Expected one of: ${entries.joinToString { it.wireName }}.",
                    )
            }
    }
}

/**
 * Uniform strategy contract for verifying access tokens and reporting provider health.
 */
interface AuthProviderStrategy {
    val kind: AuthProviderKind
    val realm: String

    fun verifyToken(token: String): TokenVerificationResult

    fun checkHealth(): ComponentHealth
}

/**
 * Composite/Strategy facade hiding the active authentication provider behind a single port.
 */
interface AuthProviderManager {
    val activeKind: AuthProviderKind
    val activeStrategy: AuthProviderStrategy

    fun verifyToken(token: String): TokenVerificationResult

    fun checkHealth(): ComponentHealth
}
