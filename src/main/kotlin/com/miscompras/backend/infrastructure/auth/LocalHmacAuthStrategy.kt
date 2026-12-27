package com.miscompras.backend.infrastructure.auth

import com.miscompras.backend.contracts.health.ComponentHealth
import com.miscompras.backend.contracts.health.HealthStatus
import com.miscompras.backend.contracts.security.AuthProviderKind
import com.miscompras.backend.contracts.security.AuthProviderStrategy
import com.miscompras.backend.contracts.security.TokenVerificationResult
import com.miscompras.backend.contracts.security.TokenVerifier

/**
 * [AuthProviderStrategy] wrapping the local HS256 [TokenVerifier] (and local anonymous sessions).
 */
class LocalHmacAuthStrategy(
    private val tokenVerifier: TokenVerifier,
) : AuthProviderStrategy {
    override val kind: AuthProviderKind = AuthProviderKind.LOCAL_HMAC

    override val realm: String
        get() = tokenVerifier.realm

    override fun verifyToken(token: String): TokenVerificationResult = tokenVerifier.verifyToken(token)

    override fun checkHealth(): ComponentHealth =
        ComponentHealth(
            component = "auth_provider_${kind.wireName}",
            status = HealthStatus.Healthy,
        )
}
