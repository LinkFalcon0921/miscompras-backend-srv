package com.miscompras.backend.security

import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import com.auth0.jwt.exceptions.TokenExpiredException
import com.auth0.jwt.interfaces.JWTVerifier
import com.miscompras.backend.contracts.config.JwtConfig
import com.miscompras.backend.contracts.security.AuthenticatedPrincipalPayload
import com.miscompras.backend.contracts.security.TokenService
import com.miscompras.backend.contracts.security.TokenVerificationResult
import java.time.Clock
import java.util.Date
import java.util.UUID

class DefaultJwtTokenService(
    private val config: JwtConfig,
    private val clock: Clock = Clock.systemUTC(),
) : TokenService,
    JwtVerifierProvider {
    private val algorithm: Algorithm = Algorithm.HMAC256(config.secret)

    private val jwtVerifier: JWTVerifier =
        JWT
            .require(algorithm)
            .withIssuer(config.issuer)
            .withAudience(config.audience)
            .build()

    override val realm: String
        get() = config.realm

    override fun generateToken(
        subject: String,
        roomId: String?,
        expiresInSeconds: Long?,
    ): String {
        val now = clock.instant()
        val ttl = expiresInSeconds ?: config.expirationSeconds
        val expiresAt = now.plusSeconds(ttl)

        return JWT
            .create()
            .withJWTId(UUID.randomUUID().toString())
            .withIssuer(config.issuer)
            .withAudience(config.audience)
            .withSubject(subject)
            .apply {
                if (!roomId.isNullOrBlank()) {
                    withClaim(CLAIM_ROOM_ID, roomId)
                }
            }.withIssuedAt(Date.from(now))
            .withExpiresAt(Date.from(expiresAt))
            .sign(algorithm)
    }

    override fun verifyToken(token: String): TokenVerificationResult =
        try {
            val decoded = jwtVerifier.verify(token)
            val subject = decoded.subject
            if (subject.isNullOrBlank()) {
                TokenVerificationResult.Invalid("Token is missing required subject claim.")
            } else {
                val roomId = decoded.getClaim(CLAIM_ROOM_ID)?.asString()?.takeIf { it.isNotBlank() }
                TokenVerificationResult.Valid(
                    AuthenticatedPrincipalPayload(subject = subject, roomId = roomId),
                )
            }
        } catch (ex: TokenExpiredException) {
            TokenVerificationResult.Expired(ex.message ?: "Token has expired.")
        } catch (ex: Exception) {
            TokenVerificationResult.Invalid(ex.message ?: "Token verification failed.")
        }

    override fun verifier(): JWTVerifier = jwtVerifier

    companion object {
        const val CLAIM_ROOM_ID = "roomId"
    }
}
