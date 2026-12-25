package com.miscompras.backend.infrastructure.security

import com.auth0.jwk.JwkException
import com.auth0.jwk.JwkProvider
import com.auth0.jwk.JwkProviderBuilder
import com.auth0.jwt.JWT
import com.auth0.jwt.JWTVerifier
import com.auth0.jwt.algorithms.Algorithm
import com.auth0.jwt.exceptions.JWTVerificationException
import com.auth0.jwt.interfaces.RSAKeyProvider
import com.miscompras.backend.contracts.common.ClockProvider
import com.miscompras.backend.contracts.config.JwtConfig
import com.miscompras.backend.contracts.config.JwtMode
import java.net.URI
import java.security.interfaces.RSAPrivateKey
import java.security.interfaces.RSAPublicKey
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.TimeUnit

/**
 * Asymmetric RS256 [JwtVerifierProvider] backed by an OIDC JWKS endpoint (Rauthy) using
 * [JwkProviderBuilder] with bounded caching, rate-limited key fetches, tight HTTP timeouts,
 * and dynamic `kid` rotation without service restarts.
 */
class DefaultJwksJwtVerifierProvider(
    private val config: JwtConfig,
    private val clockProvider: ClockProvider,
    jwkProviderOverride: JwkProvider? = null,
) : JwtVerifierProvider {
    private val jwkProvider: JwkProvider
    private val jwtVerifier: JWTVerifier

    init {
        require(config.mode == JwtMode.JWKS) {
            "DefaultJwksJwtVerifierProvider requires JwtConfig.mode == JwtMode.JWKS."
        }
        val resolvedJwksUrl =
            requireNotNull(config.jwksUrl?.takeIf { it.isNotBlank() }) {
                "JwtConfig.jwksUrl must not be blank in JWKS mode."
            }

        jwkProvider =
            jwkProviderOverride
                ?: JwkProviderBuilder(URI(resolvedJwksUrl).toURL())
                    .timeouts(config.jwksConnectTimeoutMs, config.jwksReadTimeoutMs)
                    .cached(config.jwksCacheSize, config.jwksCacheTtlSeconds, TimeUnit.SECONDS)
                    .rateLimited(config.jwksRateLimitBucketSize, 1L, TimeUnit.MINUTES)
                    .build()

        val rsaKeyProvider =
            object : RSAKeyProvider {
                override fun getPublicKeyById(keyId: String?): RSAPublicKey {
                    if (keyId.isNullOrBlank()) {
                        throw JWTVerificationException("JWT header is missing required 'kid' claim.")
                    }
                    val jwk =
                        try {
                            jwkProvider.get(keyId)
                        } catch (ex: JwkException) {
                            throw JWTVerificationException("Unable to resolve JWK for requested kid.", ex)
                        }
                    return jwk.publicKey as? RSAPublicKey
                        ?: throw JWTVerificationException("Resolved JWK is not an RSA public key.")
                }

                override fun getPrivateKey(): RSAPrivateKey? = null

                override fun getPrivateKeyId(): String? = null
            }

        val verification =
            JWT
                .require(Algorithm.RSA256(rsaKeyProvider))
                .withIssuer(config.issuer)
                .withAudience(config.audience)
                .withClaimPresence(CLAIM_SUBJECT)
                .withClaimPresence(CLAIM_EXPIRES_AT)
                .acceptLeeway(config.leewaySeconds) as JWTVerifier.BaseVerification

        jwtVerifier = verification.build(ClockProviderAdapter(clockProvider))
    }

    override val mode: JwtMode
        get() = JwtMode.JWKS

    override val realm: String
        get() = config.realm

    override val audience: String
        get() = config.audience

    override fun verifier(): JWTVerifier = jwtVerifier

    private class ClockProviderAdapter(
        private val provider: ClockProvider,
    ) : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC

        override fun withZone(zone: ZoneId): Clock = this

        override fun instant(): Instant = Instant.ofEpochMilli(provider.nowEpochMillis())
    }

    private companion object {
        const val CLAIM_SUBJECT: String = "sub"
        const val CLAIM_EXPIRES_AT: String = "exp"
    }
}
