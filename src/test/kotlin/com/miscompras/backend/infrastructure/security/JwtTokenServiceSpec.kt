package com.miscompras.backend.infrastructure.security

import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import com.miscompras.backend.contracts.common.ClockProvider
import com.miscompras.backend.contracts.common.IdGenerator
import com.miscompras.backend.contracts.config.JwtConfig
import com.miscompras.backend.contracts.security.AuthenticatedPrincipalPayload
import com.miscompras.backend.contracts.security.TokenVerificationResult
import com.miscompras.core.contracts.ApiErrorCode
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.maps.shouldNotContainKey
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import java.time.Instant

class JwtTokenServiceSpec :
    DescribeSpec({
        class MutableClockProvider(
            var epochMillis: Long,
        ) : ClockProvider {
            override fun nowEpochMillis(): Long = epochMillis

            override fun nowIsoUtc(): String = Instant.ofEpochMilli(epochMillis).toString()

            fun advanceSeconds(seconds: Long) {
                epochMillis += seconds * 1_000L
            }
        }

        class SequenceIdGenerator(
            private val ids: List<String>,
        ) : IdGenerator {
            private var index = 0

            override fun nextId(): String = ids[index++ % ids.size]
        }

        val secret = "0123456789abcdef0123456789abcdef-jwt-key"
        val baseConfig =
            JwtConfig(
                secret = secret,
                issuer = "miscompras-backend",
                audience = "miscompras-clients",
                realm = "miscompras-api",
                expirationSeconds = 300L,
                leewaySeconds = 0L,
            )

        describe("DefaultJwtTokenService (JwtTokenService)") {
            it("issues and verifies a deterministic access token with minimal Zero-Knowledge claims") {
                val clock = MutableClockProvider(epochMillis = 1_700_000_000_000L)
                val ids = SequenceIdGenerator(listOf("jti-deterministic-001"))
                val service = JwtTokenService(baseConfig, clock, ids)

                val token = service.generateToken(userId = "user-42")
                val decoded = JWT.decode(token)

                decoded.issuer shouldBe "miscompras-backend"
                decoded.audience shouldContain "miscompras-clients"
                decoded.subject shouldBe "user-42"
                decoded.id shouldBe "jti-deterministic-001"
                decoded.getClaim(DefaultJwtTokenService.CLAIM_TOKEN_TYPE).asString() shouldBe "access"
                decoded.issuedAtAsInstant shouldBe Instant.ofEpochSecond(1_700_000_000L)
                decoded.notBeforeAsInstant shouldBe Instant.ofEpochSecond(1_700_000_000L)
                decoded.expiresAtAsInstant shouldBe Instant.ofEpochSecond(1_700_000_300L)
                // Zero-Knowledge: no PII or room claims
                decoded.claims shouldNotContainKey "roomId"
                decoded.claims shouldNotContainKey "email"

                val verified = service.verifyToken(token).shouldBeInstanceOf<TokenVerificationResult.Valid>()
                verified.principal shouldBe
                    AuthenticatedPrincipalPayload(
                        userId = "user-42",
                        tokenId = "jti-deterministic-001",
                        tokenType = AuthenticatedPrincipalPayload.TOKEN_TYPE_ACCESS,
                        issuedAtEpochSeconds = 1_700_000_000L,
                        expiresAtEpochSeconds = 1_700_000_300L,
                    )
            }

            it("rejects an expired token deterministically when the injected ClockProvider advances") {
                val clock = MutableClockProvider(epochMillis = 1_700_000_000_000L)
                val service = JwtTokenService(baseConfig, clock, SequenceIdGenerator(listOf("jti-exp-1")))

                val token = service.generateToken(userId = "user-42", expiresInSeconds = 60L)
                clock.advanceSeconds(59L)
                service.verifyToken(token).shouldBeInstanceOf<TokenVerificationResult.Valid>()

                clock.advanceSeconds(2L) // now = issuedAt + 61s -> expired
                val expired = service.verifyToken(token).shouldBeInstanceOf<TokenVerificationResult.Expired>()
                expired.error.errorCode shouldBe ApiErrorCode.UNAUTHORIZED
                expired.error.httpStatus shouldBe 401
                expired.error.details["reason"] shouldBe "token_expired"
                expired.error.message shouldNotContain "1700000"
            }

            it("honors configured leewaySeconds on expiration boundaries") {
                val clock = MutableClockProvider(epochMillis = 1_700_000_000_000L)
                val service =
                    JwtTokenService(
                        config = baseConfig.copy(leewaySeconds = 5L),
                        clockProvider = clock,
                        idGenerator = SequenceIdGenerator(listOf("jti-leeway-1")),
                    )

                val token = service.generateToken(userId = "user-42", expiresInSeconds = 60L)
                clock.advanceSeconds(63L) // within 5s leeway
                service.verifyToken(token).shouldBeInstanceOf<TokenVerificationResult.Valid>()

                clock.advanceSeconds(3L) // now +66s > 60s + 5s leeway
                service.verifyToken(token).shouldBeInstanceOf<TokenVerificationResult.Expired>()
            }

            it("rejects tokens signed with a different secret without leaking parser internals") {
                val clock = MutableClockProvider(epochMillis = 1_700_000_000_000L)
                val issuerService =
                    JwtTokenService(
                        config = baseConfig.copy(secret = "other-secret-key-with-at-least-32-bytes!!"),
                        clockProvider = clock,
                        idGenerator = SequenceIdGenerator(listOf("jti-other-secret")),
                    )
                val verifierService = JwtTokenService(baseConfig, clock, SequenceIdGenerator(listOf("jti-1")))

                val forged = issuerService.generateToken(userId = "user-42")
                val result = verifierService.verifyToken(forged).shouldBeInstanceOf<TokenVerificationResult.Invalid>()
                result.error.errorCode shouldBe ApiErrorCode.UNAUTHORIZED
                result.error.httpStatus shouldBe 401
                result.error.details["reason"] shouldBe "token_invalid"
                result.error.message shouldNotContain "Signature"
            }

            it("rejects tokens with mismatched issuer or audience") {
                val clock = MutableClockProvider(epochMillis = 1_700_000_000_000L)
                val verifierService = JwtTokenService(baseConfig, clock, SequenceIdGenerator(listOf("jti-1")))

                val wrongIssuerService =
                    JwtTokenService(
                        config = baseConfig.copy(issuer = "wrong-issuer"),
                        clockProvider = clock,
                        idGenerator = SequenceIdGenerator(listOf("jti-wrong-iss")),
                    )
                verifierService
                    .verifyToken(wrongIssuerService.generateToken("user-1"))
                    .shouldBeInstanceOf<TokenVerificationResult.Invalid>()

                val wrongAudienceService =
                    JwtTokenService(
                        config = baseConfig.copy(audience = "wrong-audience"),
                        clockProvider = clock,
                        idGenerator = SequenceIdGenerator(listOf("jti-wrong-aud")),
                    )
                verifierService
                    .verifyToken(wrongAudienceService.generateToken("user-1"))
                    .shouldBeInstanceOf<TokenVerificationResult.Invalid>()
            }

            it("rejects malformed, blank, subject-less, jti-less, and non-access tokens") {
                val clock = MutableClockProvider(epochMillis = 1_700_000_000_000L)
                val service = JwtTokenService(baseConfig, clock, SequenceIdGenerator(listOf("jti-1")))
                val alg = Algorithm.HMAC256(secret.encodeToByteArray())
                val now = Instant.ofEpochSecond(1_700_000_000L)
                val exp = now.plusSeconds(300L)

                service.verifyToken("").shouldBeInstanceOf<TokenVerificationResult.Invalid>()
                service.verifyToken("   ").shouldBeInstanceOf<TokenVerificationResult.Invalid>()
                service.verifyToken("not.a.valid.jwt").shouldBeInstanceOf<TokenVerificationResult.Invalid>()

                val withoutSub =
                    JWT
                        .create()
                        .withJWTId("jti-nosub")
                        .withIssuer(baseConfig.issuer)
                        .withAudience(baseConfig.audience)
                        .withClaim(DefaultJwtTokenService.CLAIM_TOKEN_TYPE, "access")
                        .withIssuedAt(now)
                        .withExpiresAt(exp)
                        .sign(alg)
                service.verifyToken(withoutSub).shouldBeInstanceOf<TokenVerificationResult.Invalid>()

                val blankSub =
                    JWT
                        .create()
                        .withJWTId("jti-blanksub")
                        .withIssuer(baseConfig.issuer)
                        .withAudience(baseConfig.audience)
                        .withSubject("   ")
                        .withClaim(DefaultJwtTokenService.CLAIM_TOKEN_TYPE, "access")
                        .withIssuedAt(now)
                        .withExpiresAt(exp)
                        .sign(alg)
                service.verifyToken(blankSub).shouldBeInstanceOf<TokenVerificationResult.Invalid>()

                val refreshTyp =
                    JWT
                        .create()
                        .withJWTId("jti-refresh")
                        .withIssuer(baseConfig.issuer)
                        .withAudience(baseConfig.audience)
                        .withSubject("user-42")
                        .withClaim(DefaultJwtTokenService.CLAIM_TOKEN_TYPE, "refresh")
                        .withIssuedAt(now)
                        .withExpiresAt(exp)
                        .sign(alg)
                service.verifyToken(refreshTyp).shouldBeInstanceOf<TokenVerificationResult.Invalid>()

                shouldThrow<IllegalArgumentException> {
                    service.generateToken(userId = "  ")
                }
                shouldThrow<IllegalArgumentException> {
                    service.generateToken(userId = "user-1", expiresInSeconds = 0L)
                }
            }
        }
    })
