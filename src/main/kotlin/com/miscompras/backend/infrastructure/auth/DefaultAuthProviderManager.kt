package com.miscompras.backend.infrastructure.auth

import com.miscompras.backend.contracts.config.ConfigValidationException
import com.miscompras.backend.contracts.health.ComponentHealth
import com.miscompras.backend.contracts.security.AuthProviderKind
import com.miscompras.backend.contracts.security.AuthProviderManager
import com.miscompras.backend.contracts.security.AuthProviderStrategy
import com.miscompras.backend.contracts.security.TokenVerificationResult

/**
 * Composite/Strategy [AuthProviderManager] selecting the active [AuthProviderStrategy]
 * by [AuthProviderKind] and failing fast with [ConfigValidationException] when a reserved
 * or unregistered provider (such as `SUPABASE`) is requested.
 */
class DefaultAuthProviderManager(
    override val activeKind: AuthProviderKind,
    strategies: List<AuthProviderStrategy>,
) : AuthProviderManager {
    override val activeStrategy: AuthProviderStrategy = resolveStrategy(activeKind, strategies)

    override fun verifyToken(token: String): TokenVerificationResult = activeStrategy.verifyToken(token)

    override fun checkHealth(): ComponentHealth = activeStrategy.checkHealth()

    private fun resolveStrategy(
        kind: AuthProviderKind,
        strategies: List<AuthProviderStrategy>,
    ): AuthProviderStrategy {
        if (kind == AuthProviderKind.SUPABASE) {
            throw ConfigValidationException(
                listOf(
                    "AUTH_PROVIDER='supabase' is reserved for 0.9.0 and is not enabled yet. " +
                        "Active providers: ${AuthProviderKind.LOCAL_HMAC.wireName}, ${AuthProviderKind.RAUTHY_JWKS.wireName}.",
                ),
            )
        }
        val byKind = strategies.associateBy { it.kind }
        return byKind[kind]
            ?: throw ConfigValidationException(
                listOf(
                    "No AuthProviderStrategy registered for AUTH_PROVIDER='${kind.wireName}'.",
                ),
            )
    }
}
