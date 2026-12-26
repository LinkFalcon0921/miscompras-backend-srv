package com.miscompras.backend.infrastructure.security

import com.auth0.jwt.JWT
import com.auth0.jwt.JWTVerifier
import com.auth0.jwt.algorithms.Algorithm
import com.auth0.jwt.exceptions.JWTVerificationException
import com.auth0.jwt.exceptions.TokenExpiredException
import com.miscompras.backend.contracts.common.ClockProvider
import com.miscompras.backend.contracts.common.IdGenerator
import com.miscompras.backend.contracts.config.JwtConfig
import com.miscompras.backend.contracts.config.JwtMode
import com.miscompras.backend.contracts.security.AuthenticatedPrincipalPayload
import com.miscompras.backend.contracts.security.TokenService
import com.miscompras.backend.contracts.security.TokenVerificationResult
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Alias preserving ergonomic references while satisfying GEMINI.md `Default<Name>` DIP convention.
 */
typealias JwtTokenService = DefaultJwtTokenService

/**
 * HMAC-SHA256 implementation of [TokenService] and [JwtVerifierProvider].
 *
 * Uses [ClockProvider] for all `iat`, `nbf`, and `exp` issuance/verification and [IdGenerator]
 * for `jti` claims so tests remain 100% deterministic without `Thread.sleep`.
 * Emits only minimal Zero-Knowledge claims (`iss`, `aud`, `sub`, `jti`, `iat`, `nbf`, `exp`, `typ`).
 */
class DefaultJwtTokenService(
    private val config: JwtConfig,
    private val clockProvider: ClockProvider,
    private val idGenerator: IdGenerator,
) : TokenService,
    JwtVerifierProvider {
    private val algorithm: Algorithm
    private val jwtVerifier: JWTVerifier

    init {
        val secretBytes = config.secret.encodeToByteArray()
        require(secretBytes.size >= JwtConfig.MIN_SECRET_BYTES) {
            "JWT secret must be at least ${JwtConfig.MIN_SECRET_BYTES} bytes."
        }
        algorithm = Algorithm.HMAC256(secretBytes)
        val verification =
            JWT
                .require(algorithm)
                .withIssuer(config.issuer)
                .withAudience(config.audience)
                .withClaim(CLAIM_TOKEN_TYPE, AuthenticatedPrincipalPayload.TOKEN_TYPE_ACCESS)
                .withClaimPresence(CLAIM_SUBJECT)
                .withClaimPresence(CLAIM_JWT_ID)
                .acceptLeeway(config.leewaySeconds) as JWTVerifier.BaseVerification
        jwtVerifier = verification.build(ClockProviderAdapter(clockProvider))
    }

    override val mode: JwtMode
        get() = JwtMode.HMAC

    override val realm: String
        get() = config.realm

    override val audience: String
        get() = config.audience

    override fun generateToken(
        userId: String,
        expiresInSeconds: Long?,
    ): String {
        require(userId.isNotBlank()) { "userId must not be blank." }
        val ttlSeconds = expiresInSeconds ?: config.expirationSeconds
        require(ttlSeconds > 0L) { "expiresInSeconds must be > 0, got $ttlSeconds." }

        val issuedAtSeconds = clockProvider.nowEpochMillis() / MILLIS_PER_SECOND
        val expiresAtSeconds = issuedAtSeconds + ttlSeconds
        val issuedAt = Instant.ofEpochSecond(issuedAtSeconds)
        val expiresAt = Instant.ofEpochSecond(expiresAtSeconds)
        val tokenId = idGenerator.nextId()
        require(tokenId.isNotBlank()) { "Generated tokenId (jti) must not be blank." }

        return JWT
            .create()
            .withJWTId(tokenId)
            .withIssuer(config.issuer)
            .withAudience(config.audience)
            .withSubject(userId)
            .withClaim(CLAIM_TOKEN_TYPE, AuthenticatedPrincipalPayload.TOKEN_TYPE_ACCESS)
            .withIssuedAt(issuedAt)
            .withNotBefore(issuedAt)
            .withExpiresAt(expiresAt)
            .sign(algorithm)
    }

    override fun verifyToken(token: String): TokenVerificationResult {
        if (token.isBlank()) {
            return TokenVerificationResult.Invalid()
        }
        return try {
            val decoded = jwtVerifier.verify(token)
            val subject = decoded.subject?.takeIf { it.isNotBlank() }
            val tokenId = decoded.id?.takeIf { it.isNotBlank() }
            val tokenType = decoded.getClaim(CLAIM_TOKEN_TYPE)?.asString()
            val hasValidAudience = decoded.audience?.contains(config.audience) == true

            if (
                subject == null ||
                tokenId == null ||
                tokenType != AuthenticatedPrincipalPayload.TOKEN_TYPE_ACCESS ||
                !hasValidAudience
            ) {
                TokenVerificationResult.Invalid()
            } else {
                TokenVerificationResult.Valid(
                    AuthenticatedPrincipalPayload(
                        userId = subject,
                        tokenId = tokenId,
                        tokenType = tokenType,
                        issuedAtEpochSeconds = decoded.issuedAtAsInstant?.epochSecond,
                        expiresAtEpochSeconds = decoded.expiresAtAsInstant?.epochSecond,
                    ),
                )
            }
        } catch (_: TokenExpiredException) {
            TokenVerificationResult.Expired()
        } catch (_: JWTVerificationException) {
            TokenVerificationResult.Invalid()
        } catch (_: IllegalArgumentException) {
            TokenVerificationResult.Invalid()
        }
    }

    override fun verifier(): JWTVerifier = jwtVerifier

    private class ClockProviderAdapter(
        private val provider: ClockProvider,
    ) : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC

        override fun withZone(zone: ZoneId): Clock = this

        override fun instant(): Instant = Instant.ofEpochMilli(provider.nowEpochMillis())
    }

    companion object {
        const val CLAIM_TOKEN_TYPE: String = AuthenticatedPrincipalPayload.CLAIM_TOKEN_TYPE
        private const val CLAIM_SUBJECT: String = "sub"
        private const val CLAIM_JWT_ID: String = "jti"
        private const val MILLIS_PER_SECOND: Long = 1_000L
    }
}
