package com.miscompras.backend.infrastructure.security

import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import com.miscompras.backend.contracts.common.ClockProvider
import com.miscompras.backend.contracts.config.JwtConfig
import com.miscompras.backend.contracts.config.JwtMode
import com.miscompras.backend.contracts.security.TokenVerificationResult
import com.miscompras.backend.errors.DefaultErrorHandlerChainFactory
import com.miscompras.backend.infrastructure.db.repositories.DefaultSqlExceptionMapper
import com.miscompras.backend.plugins.configureSecurity
import com.miscompras.backend.plugins.configureSerialization
import com.miscompras.backend.plugins.configureSse
import com.miscompras.backend.plugins.configureStatusPages
import com.miscompras.backend.routes.systemRoutes
import com.sun.net.httpserver.HttpServer
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import io.kotest.matchers.types.shouldBeInstanceOf
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import java.math.BigInteger
import java.net.InetSocketAddress
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPrivateKey
import java.security.interfaces.RSAPublicKey
import java.time.Instant
import java.util.Base64
import java.util.concurrent.atomic.AtomicReference

class JwksVerifierSpec :
    DescribeSpec({
        class MutableClock(
            var epochMs: Long,
        ) : ClockProvider {
            override fun nowEpochMillis(): Long = epochMs

            override fun nowIsoUtc(): String = Instant.ofEpochMilli(epochMs).toString()
        }

        fun generateRsaKeyPair(): KeyPair {
            val generator = KeyPairGenerator.getInstance("RSA")
            generator.initialize(2048)
            return generator.generateKeyPair()
        }

        fun base64UrlUnsigned(value: BigInteger): String {
            val raw = value.toByteArray()
            val unsigned = if (raw.size > 1 && raw[0] == 0.toByte()) raw.copyOfRange(1, raw.size) else raw
            return Base64.getUrlEncoder().withoutPadding().encodeToString(unsigned)
        }

        fun jwkJson(
            kid: String,
            publicKey: RSAPublicKey,
        ): String {
            val n = base64UrlUnsigned(publicKey.modulus)
            val e = base64UrlUnsigned(publicKey.publicExponent)
            return """{"kty":"RSA","use":"sig","alg":"RS256","kid":"$kid","n":"$n","e":"$e"}"""
        }

        fun signRs256(
            keyPair: KeyPair,
            kid: String,
            issuer: String = "https://auth.miscompras.test/auth/v1",
            audience: String = "miscompras-api",
            subject: String = "user-rauthy-1",
            issuedAtSeconds: Long = 1_750_000_000L,
            expiresAtSeconds: Long = 1_750_003_600L,
            jti: String? = null,
            payloadTyp: String? = "Bearer",
        ): String {
            val builder =
                JWT
                    .create()
                    .withKeyId(kid)
                    .withIssuer(issuer)
                    .withAudience(audience)
                    .withSubject(subject)
                    .withIssuedAt(Instant.ofEpochSecond(issuedAtSeconds))
                    .withExpiresAt(Instant.ofEpochSecond(expiresAtSeconds))
            if (jti != null) {
                builder.withJWTId(jti)
            }
            if (payloadTyp != null) {
                builder.withClaim("typ", payloadTyp)
            }
            return builder.sign(Algorithm.RSA256(keyPair.public as RSAPublicKey, keyPair.private as RSAPrivateKey))
        }

        describe("DefaultJwksJwtVerifierProvider & UnsupportedJwksTokenService (RS256)") {
            val key1 = generateRsaKeyPair()
            val key2 = generateRsaKeyPair()
            val unknownKey = generateRsaKeyPair()
            val activeJwksJson = AtomicReference("""{"keys":[${jwkJson("kid-1", key1.public as RSAPublicKey)}]}""")

            val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
            server.createContext("/.well-known/jwks.json") { exchange ->
                val body = activeJwksJson.get().toByteArray(Charsets.UTF_8)
                exchange.responseHeaders.add("Content-Type", "application/json")
                exchange.sendResponseHeaders(200, body.size.toLong())
                exchange.responseBody.use { it.write(body) }
            }
            server.start()

            afterSpec {
                server.stop(0)
            }

            val jwksUrl = "http://127.0.0.1:${server.address.port}/.well-known/jwks.json"
            val jwksConfig =
                JwtConfig(
                    mode = JwtMode.JWKS,
                    jwksUrl = jwksUrl,
                    issuer = "https://auth.miscompras.test/auth/v1",
                    audience = "miscompras-api",
                    jwksCacheSize = 10L,
                    jwksCacheTtlSeconds = 300L,
                    jwksRateLimitBucketSize = 20L,
                )

            it("validates RS256 tokens, supports kid rotation without restart, and derives deterministic tokenId when jti is absent") {
                val clock = MutableClock(epochMs = 1_750_000_100_000L)
                val verifierProvider = DefaultJwksJwtVerifierProvider(config = jwksConfig, clockProvider = clock)
                val tokenService = UnsupportedJwksTokenService(config = jwksConfig, verifierProvider = verifierProvider)

                shouldThrow<UnsupportedOperationException> {
                    tokenService.generateToken("user-rauthy-1")
                }

                val token1 = signRs256(keyPair = key1, kid = "kid-1", jti = null, payloadTyp = "Bearer")
                val res1 = tokenService.verifyToken(token1).shouldBeInstanceOf<TokenVerificationResult.Valid>()
                res1.principal.userId shouldBe "user-rauthy-1"
                res1.principal.tokenId shouldStartWith "jwks:"
                val res1Repeat = tokenService.verifyToken(token1).shouldBeInstanceOf<TokenVerificationResult.Valid>()
                res1Repeat.principal.tokenId shouldBe res1.principal.tokenId

                // Rotate JWKS to include kid-2 without restarting verifierProvider
                activeJwksJson.set(
                    """{"keys":[${jwkJson("kid-1", key1.public as RSAPublicKey)},${jwkJson("kid-2", key2.public as RSAPublicKey)}]}""",
                )
                val token2 = signRs256(keyPair = key2, kid = "kid-2", jti = "rauthy-jti-2", payloadTyp = null)
                val res2 = tokenService.verifyToken(token2).shouldBeInstanceOf<TokenVerificationResult.Valid>()
                res2.principal.userId shouldBe "user-rauthy-1"
                res2.principal.tokenId shouldBe "rauthy-jti-2"
            }

            it("rejects invalid signature, wrong issuer, wrong audience, expired tokens, and Refresh/ID typ claims") {
                val clock = MutableClock(epochMs = 1_750_000_100_000L)
                val verifierProvider = DefaultJwksJwtVerifierProvider(config = jwksConfig, clockProvider = clock)
                val tokenService = UnsupportedJwksTokenService(config = jwksConfig, verifierProvider = verifierProvider)

                // Invalid signature (signed with unknown RSA key claiming kid-1)
                val badSig = signRs256(keyPair = unknownKey, kid = "kid-1")
                tokenService.verifyToken(badSig).shouldBeInstanceOf<TokenVerificationResult.Invalid>()

                // Wrong issuer
                val badIssuer = signRs256(keyPair = key1, kid = "kid-1", issuer = "https://evil.example.com")
                tokenService.verifyToken(badIssuer).shouldBeInstanceOf<TokenVerificationResult.Invalid>()

                // Wrong audience
                val badAudience = signRs256(keyPair = key1, kid = "kid-1", audience = "other-api")
                tokenService.verifyToken(badAudience).shouldBeInstanceOf<TokenVerificationResult.Invalid>()

                // Refresh & ID tokens rejected explicitly
                val refreshToken = signRs256(keyPair = key1, kid = "kid-1", payloadTyp = "Refresh")
                tokenService.verifyToken(refreshToken).shouldBeInstanceOf<TokenVerificationResult.Invalid>()
                val idToken = signRs256(keyPair = key1, kid = "kid-1", payloadTyp = "ID")
                tokenService.verifyToken(idToken).shouldBeInstanceOf<TokenVerificationResult.Invalid>()

                // Expired token
                clock.epochMs = 1_750_004_000_000L
                val expiredToken = signRs256(keyPair = key1, kid = "kid-1")
                tokenService.verifyToken(expiredToken).shouldBeInstanceOf<TokenVerificationResult.Expired>()
            }

            it("authenticates Rauthy RS256 access tokens in Ktor Security plugin and rejects Refresh tokens with 401") {
                val clock = MutableClock(epochMs = 1_750_000_100_000L)
                val verifierProvider = DefaultJwksJwtVerifierProvider(config = jwksConfig, clockProvider = clock)
                val validToken = signRs256(keyPair = key1, kid = "kid-1", jti = null, payloadTyp = "Bearer")
                val refreshToken = signRs256(keyPair = key1, kid = "kid-1", jti = "ref-1", payloadTyp = "Refresh")

                testApplication {
                    application {
                        configureSerialization()
                        configureStatusPages(DefaultErrorHandlerChainFactory(DefaultSqlExceptionMapper()).create())
                        configureSecurity(verifierProvider)
                        configureSse()
                        routing {
                            systemRoutes()
                        }
                    }

                    val okResponse =
                        client.get("/api/v1/system/ping") {
                            header(HttpHeaders.Authorization, "Bearer $validToken")
                        }
                    okResponse.status shouldBe HttpStatusCode.OK

                    val rejectedRefresh =
                        client.get("/api/v1/system/ping") {
                            header(HttpHeaders.Authorization, "Bearer $refreshToken")
                        }
                    rejectedRefresh.status shouldBe HttpStatusCode.Unauthorized
                }
            }
        }
    })
