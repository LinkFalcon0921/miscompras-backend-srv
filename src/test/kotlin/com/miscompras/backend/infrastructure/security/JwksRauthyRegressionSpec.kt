package com.miscompras.backend.infrastructure.security

import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import com.miscompras.backend.config.DefaultEnvConfigLoader
import com.miscompras.backend.contracts.common.ClockProvider
import com.miscompras.backend.contracts.config.AppConfig
import com.miscompras.backend.contracts.config.AppEnvironment
import com.miscompras.backend.contracts.config.ConfigValidationException
import com.miscompras.backend.contracts.config.CorsConfig
import com.miscompras.backend.contracts.config.DatabaseEngineConfig
import com.miscompras.backend.contracts.config.JwtConfig
import com.miscompras.backend.contracts.config.JwtMode
import com.miscompras.backend.contracts.config.RateLimitConfig
import com.miscompras.backend.contracts.config.RedisConfig
import com.miscompras.backend.module
import com.miscompras.core.contracts.ApiHeaders
import com.miscompras.core.contracts.ApiRoutes
import com.miscompras.core.contracts.CreateRoomRequest
import com.miscompras.core.contracts.ListRoomsResponse
import com.miscompras.core.contracts.RoomResponse
import com.miscompras.core.models.DefaultEncryptionAlgorithms
import com.miscompras.core.models.EncryptedEnvelope
import com.miscompras.core.models.RoomLifecycleMode
import com.miscompras.core.models.createCoreJson
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import kotlinx.serialization.encodeToString
import org.koin.dsl.module
import java.math.BigInteger
import java.nio.file.Files
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPrivateKey
import java.security.interfaces.RSAPublicKey
import java.time.Instant
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class JwksRauthyRegressionSpec :
    DescribeSpec({
        val json = createCoreJson()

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
            kid: String?,
            issuer: String = "https://auth.miscompras.test/auth/v1",
            audience: String = "miscompras-api",
            subject: String = "rauthy-user-1",
            issuedAtSeconds: Long = 1_750_000_000L,
            expiresAtSeconds: Long = 1_750_003_600L,
            payloadTyp: String? = "Bearer",
        ): String {
            val builder =
                JWT
                    .create()
                    .withIssuer(issuer)
                    .withAudience(audience)
                    .withSubject(subject)
                    .withIssuedAt(Instant.ofEpochSecond(issuedAtSeconds))
                    .withExpiresAt(Instant.ofEpochSecond(expiresAtSeconds))
            if (kid != null) builder.withKeyId(kid)
            if (payloadTyp != null) builder.withClaim("typ", payloadTyp)
            return builder.sign(Algorithm.RSA256(keyPair.public as RSAPublicKey, keyPair.private as RSAPrivateKey))
        }

        describe("JWT_MODE=jwks fail-fast configuration validation") {
            fun baseJwksEnv(overrides: Map<String, String> = emptyMap()): Map<String, String> =
                mapOf(
                    "APP_ENV" to "staging",
                    "DATABASE_ENGINE" to "POSTGRESQL",
                    "DATABASE_URL" to "jdbc:postgresql://localhost:5432/miscompras",
                    "DATABASE_USER" to "miscompras",
                    "DATABASE_PASSWORD" to "secret",
                    "CORS_ALLOWED_ORIGINS" to "https://staging.miscompras.app",
                    "JWT_MODE" to "jwks",
                    "JWT_JWKS_URL" to "https://auth.miscompras.app/auth/v1/oidc/certs",
                    "JWT_ISSUER" to "https://auth.miscompras.app/auth/v1",
                    "JWT_AUDIENCE" to "miscompras-api",
                ) + overrides

            it("fails fast when JWT_JWKS_URL, JWT_ISSUER, or JWT_AUDIENCE are missing in jwks mode") {
                val missing = baseJwksEnv() - setOf("JWT_JWKS_URL", "JWT_ISSUER", "JWT_AUDIENCE")
                val ex =
                    shouldThrow<ConfigValidationException> {
                        DefaultEnvConfigLoader { missing[it] }.load()
                    }
                ex.message shouldContain "JWT_JWKS_URL"
                ex.message shouldContain "JWT_ISSUER"
                ex.message shouldContain "JWT_AUDIENCE"
            }

            it("fails fast on malformed JWT_JWKS_URL URI") {
                val malformed = baseJwksEnv(mapOf("JWT_JWKS_URL" to "https://invalid host/certs"))
                val ex =
                    shouldThrow<ConfigValidationException> {
                        DefaultEnvConfigLoader { malformed[it] }.load()
                    }
                ex.message shouldContain "Invalid JWT_JWKS_URL"
            }

            it("rejects non-HTTPS JWT_JWKS_URL in staging and production while allowing http in local") {
                listOf("staging", "production").forEach { envName ->
                    val env =
                        baseJwksEnv(
                            mapOf(
                                "APP_ENV" to envName,
                                "JWT_JWKS_URL" to "http://auth.internal:8080/auth/v1/oidc/certs",
                            ),
                        )
                    val ex =
                        shouldThrow<ConfigValidationException> {
                            DefaultEnvConfigLoader { env[it] }.load()
                        }
                    ex.message shouldContain "https://"
                }

                val localEnv =
                    baseJwksEnv(
                        mapOf(
                            "APP_ENV" to "local",
                            "JWT_JWKS_URL" to "http://127.0.0.1:9000/.well-known/jwks.json",
                        ),
                    )
                DefaultEnvConfigLoader { localEnv[it] }.load().jwt.mode shouldBe JwtMode.JWKS
            }
        }

        describe("End-to-End Ktor BFF regression against embedded Ktor JWKS server (Rauthy key rotation)") {
            it("accepts kid-1, rejects invalid/expired/unknown tokens with 401, and accepts hot-rotated kid-2 without restart") {
                val key1 = generateRsaKeyPair()
                val key2 = generateRsaKeyPair()
                val unknownKey = generateRsaKeyPair()
                val activeJwksJson = AtomicReference("""{"keys":[${jwkJson("kid-1", key1.public as RSAPublicKey)}]}""")
                val jwksFetchCount = AtomicInteger(0)

                val jwksServer =
                    embeddedServer(CIO, host = "127.0.0.1", port = 0) {
                        routing {
                            get("/.well-known/jwks.json") {
                                jwksFetchCount.incrementAndGet()
                                call.respondText(
                                    text = activeJwksJson.get(),
                                    contentType = ContentType.Application.Json,
                                    status = HttpStatusCode.OK,
                                )
                            }
                        }
                    }.start(wait = false)

                val tempDir = Files.createTempDirectory("miscompras-jwks-e2e")
                try {
                    val port =
                        jwksServer.engine
                            .resolvedConnectors()
                            .first()
                            .port
                    val jwksUrl = "http://127.0.0.1:$port/.well-known/jwks.json"
                    val fixedClock =
                        object : ClockProvider {
                            override fun nowEpochMillis(): Long = 1_750_000_100_000L

                            override fun nowIsoUtc(): String = Instant.ofEpochMilli(nowEpochMillis()).toString()
                        }
                    val dbFile = tempDir.resolve("jwks_e2e.db").toAbsolutePath().toString()
                    val appConfig =
                        AppConfig(
                            environment = AppEnvironment.LOCAL,
                            port = 8080,
                            logLevel = "INFO",
                            database = DatabaseEngineConfig.Turso(primaryUrl = "jdbc:sqlite:$dbFile"),
                            redis = RedisConfig(enabled = false),
                            jwt =
                                JwtConfig(
                                    mode = JwtMode.JWKS,
                                    jwksUrl = jwksUrl,
                                    issuer = "https://auth.miscompras.test/auth/v1",
                                    audience = "miscompras-api",
                                    jwksCacheSize = 10L,
                                    jwksCacheTtlSeconds = 300L,
                                    jwksRateLimitBucketSize = 20L,
                                ),
                            cors = CorsConfig(listOf("http://localhost:3000")),
                            rateLimit = RateLimitConfig(defaultRequestsPerMinute = 200, mutationsRequestsPerMinute = 200),
                        )

                    testApplication {
                        application {
                            module(
                                appConfig = appConfig,
                                overrideModules =
                                    listOf(
                                        module {
                                            single<ClockProvider> { fixedClock }
                                        },
                                    ),
                                initializeInfrastructure = true,
                            )
                        }

                        // 1. Valid RS256 token signed with kid-1 -> POST /v1/rooms 201 Created
                        val validKid1Token = signRs256(keyPair = key1, kid = "kid-1")
                        val createRes =
                            client.post(ApiRoutes.ROOMS) {
                                header(HttpHeaders.Authorization, "Bearer $validKid1Token")
                                header(ApiHeaders.IDEMPOTENCY_KEY, "jwks-room-1")
                                contentType(ContentType.Application.Json)
                                setBody(
                                    json.encodeToString(
                                        CreateRoomRequest(
                                            lifecycleMode = RoomLifecycleMode.PERMANENT,
                                            encryptedMetadata =
                                                EncryptedEnvelope(
                                                    keyVersion = 1,
                                                    algorithm = DefaultEncryptionAlgorithms.AES_256_GCM,
                                                    nonce = "nonce-jwks",
                                                    ciphertext = "cipher-jwks",
                                                    byteLength = 32,
                                                    schemaVersion = 1,
                                                ),
                                            ownerEncryptedMemberKey = "owner-key-jwks",
                                        ),
                                    ),
                                )
                            }
                        createRes.status shouldBe HttpStatusCode.Created
                        json.decodeFromString<RoomResponse>(createRes.bodyAsText()).room.ownerUserId shouldBe "rauthy-user-1"

                        // 2. Reject invalid signature, wrong iss, wrong aud, expired token, unknown kid -> 401
                        val invalidTokens =
                            listOf(
                                signRs256(keyPair = unknownKey, kid = "kid-1"),
                                signRs256(keyPair = key1, kid = "kid-1", issuer = "https://wrong.issuer/v1"),
                                signRs256(keyPair = key1, kid = "kid-1", audience = "wrong-aud"),
                                signRs256(
                                    keyPair = key1,
                                    kid = "kid-1",
                                    issuedAtSeconds = 1_749_990_000L,
                                    expiresAtSeconds = 1_749_999_000L,
                                ),
                                signRs256(keyPair = key1, kid = "kid-does-not-exist"),
                            )
                        invalidTokens.forEach { badToken ->
                            client
                                .get(ApiRoutes.ROOMS) {
                                    header(HttpHeaders.Authorization, "Bearer $badToken")
                                }.status shouldBe HttpStatusCode.Unauthorized
                        }

                        // 3. Hot key rotation: publish kid-2 in JWKS without restarting the BFF -> 200 OK
                        val jwk1 = jwkJson("kid-1", key1.public as RSAPublicKey)
                        val jwk2 = jwkJson("kid-2", key2.public as RSAPublicKey)
                        activeJwksJson.set("""{"keys":[$jwk1,$jwk2]}""")
                        val validKid2Token = signRs256(keyPair = key2, kid = "kid-2")
                        val listAfterRotation =
                            client.get(ApiRoutes.ROOMS) {
                                header(HttpHeaders.Authorization, "Bearer $validKid2Token")
                            }
                        listAfterRotation.status shouldBe HttpStatusCode.OK
                        json.decodeFromString<ListRoomsResponse>(listAfterRotation.bodyAsText()).items shouldHaveSize 1
                    }
                } finally {
                    jwksServer.stop(gracePeriodMillis = 50, timeoutMillis = 200)
                    tempDir.toFile().deleteRecursively()
                }
            }
        }
    })
