package com.miscompras.backend.infrastructure.security

import com.auth0.jwt.exceptions.JWTVerificationException
import com.auth0.jwt.exceptions.TokenExpiredException
import com.miscompras.backend.contracts.config.JwtConfig
import com.miscompras.backend.contracts.security.TokenService
import com.miscompras.backend.contracts.security.TokenVerificationResult
import com.miscompras.backend.plugins.extractJwksPrincipalPayload

/**
 * [TokenService] implementation registered in Koin when `JWT_MODE=jwks`.
 *
 * Delegates verification to [DefaultJwksJwtVerifierProvider] and explicitly rejects token issuance
 * because access tokens are minted exclusively by the external OIDC IdP (Rauthy).
 */
class UnsupportedJwksTokenService(
    private val config: JwtConfig,
    private val verifierProvider: JwtVerifierProvider,
) : TokenService {
    override val realm: String
        get() = config.realm

    override fun generateToken(
        userId: String,
        expiresInSeconds: Long?,
    ): String =
        throw UnsupportedOperationException(
            "Token issuance is not supported in JWKS mode; tokens must be issued by Rauthy OIDC.",
        )

    override fun verifyToken(token: String): TokenVerificationResult {
        if (token.isBlank()) {
            return TokenVerificationResult.Invalid()
        }
        return try {
            val decoded = verifierProvider.verifier().verify(token)
            val principal =
                extractJwksPrincipalPayload(
                    payload = decoded,
                    expectedAudience = config.audience,
                    rawAuthorizationHeader = null,
                )
            if (principal == null) {
                TokenVerificationResult.Invalid()
            } else {
                TokenVerificationResult.Valid(principal)
            }
        } catch (_: TokenExpiredException) {
            TokenVerificationResult.Expired()
        } catch (_: JWTVerificationException) {
            TokenVerificationResult.Invalid()
        } catch (_: IllegalArgumentException) {
            TokenVerificationResult.Invalid()
        }
    }
}
