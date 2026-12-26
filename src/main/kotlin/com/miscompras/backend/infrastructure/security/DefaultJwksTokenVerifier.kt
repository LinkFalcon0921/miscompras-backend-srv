package com.miscompras.backend.infrastructure.security

import com.auth0.jwt.exceptions.JWTVerificationException
import com.auth0.jwt.exceptions.TokenExpiredException
import com.miscompras.backend.contracts.config.JwtConfig
import com.miscompras.backend.contracts.security.TokenVerificationResult
import com.miscompras.backend.contracts.security.TokenVerifier

/**
 * [TokenVerifier] implementation registered in Koin when `JWT_MODE=jwks`.
 *
 * Delegates verification to [DefaultJwksJwtVerifierProvider]; token issuance is intentionally
 * omitted from this contract (ISP/LSP) because access tokens are minted exclusively by Rauthy OIDC.
 */
class DefaultJwksTokenVerifier(
    private val config: JwtConfig,
    private val verifierProvider: JwtVerifierProvider,
) : TokenVerifier {
    override val realm: String
        get() = config.realm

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
