package com.miscompras.backend.security

import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import com.auth0.jwt.interfaces.JWTVerifier
import com.miscompras.backend.config.JwtConfig
import java.time.Clock
import java.util.Date
import java.util.UUID

class DefaultJwtTokenService(
    private val config: JwtConfig,
    private val clock: Clock = Clock.systemUTC(),
) : TokenService {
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

    override fun verifier(): JWTVerifier = jwtVerifier

    companion object {
        const val CLAIM_ROOM_ID = "roomId"
    }
}
