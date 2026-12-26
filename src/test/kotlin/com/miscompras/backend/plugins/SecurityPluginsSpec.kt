package com.miscompras.backend.plugins

import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import com.miscompras.backend.contracts.common.BackendDomainException
import com.miscompras.backend.contracts.common.ClockProvider
import com.miscompras.backend.contracts.common.IdGenerator
import com.miscompras.backend.contracts.config.AppEnvironment
import com.miscompras.backend.contracts.config.CorsConfig
import com.miscompras.backend.contracts.config.JwtConfig
import com.miscompras.backend.contracts.config.RateLimitConfig
import com.miscompras.backend.errors.DefaultErrorHandlerChainFactory
import com.miscompras.backend.infrastructure.db.repositories.DefaultSqlExceptionMapper
import com.miscompras.backend.infrastructure.redis.DefaultCacheKeyBuilder
import com.miscompras.backend.infrastructure.redis.InMemoryRateLimitStore
import com.miscompras.backend.infrastructure.security.DefaultJwtTokenService
import com.miscompras.backend.infrastructure.security.JwtTokenService
import com.miscompras.core.contracts.ApiErrorCode
import com.miscompras.core.contracts.ApiHeaders
import com.miscompras.core.contracts.ErrorCategory
import com.miscompras.core.contracts.StandardErrorCodes
import com.miscompras.core.contracts.StandardErrorResponse
import com.miscompras.core.models.createCoreJson
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.options
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.application.Application
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import kotlinx.serialization.Serializable
import java.sql.SQLException
import java.time.Instant

@Serializable
private data class ProtectedEchoResponse(
    val userId: String,
    val tokenId: String,
)

@Serializable
private data class StrictJsonPayload(
    val name: String,
    val count: Int,
)

class SecurityPluginsSpec :
    DescribeSpec({
        val json = createCoreJson()
        val jwtSecret = "phase-2-2-ktor-security-jwt-secret-32bytes+"
        val jwtConfig =
            JwtConfig(
                secret = jwtSecret,
                issuer = "miscompras-test-issuer",
                audience = "miscompras-test-clients",
                realm = "miscompras-api",
                expirationSeconds = 120L,
                leewaySeconds = 0L,
            )

        fun fixedId(id: String): IdGenerator =
            object : IdGenerator {
                override fun nextId(): String = id
            }

        class MutableClock(
            var epochMillis: Long = 1_700_000_000_000L,
        ) : ClockProvider {
            override fun nowEpochMillis(): Long = epochMillis

            override fun nowIsoUtc(): String = Instant.ofEpochMilli(epochMillis).toString()

            fun advanceSeconds(seconds: Long) {
                epochMillis += seconds * 1_000L
            }
        }

        fun Application.installTestSecurityStack(
            tokenService: JwtTokenService,
            environment: AppEnvironment = AppEnvironment.DEV,
            corsConfig: CorsConfig = CorsConfig(listOf("http://localhost:3000")),
            rateLimitConfig: RateLimitConfig =
                RateLimitConfig(
                    defaultRequestsPerMinute = 5,
                    authRequestsPerMinute = 2,
                    mutationsRequestsPerMinute = 5,
                    publicBootstrapRequestsPerMinute = 2,
                    refillPeriodSeconds = 60L,
                ),
        ) {
            configureLogging()
            configureHttpSecurity(
                environment = environment,
                corsConfig = corsConfig,
                trustForwardedHeaders = corsConfig.trustForwardedHeaders,
            )
            configureSerialization()
            configureStatusPages(DefaultErrorHandlerChainFactory(DefaultSqlExceptionMapper()).create())
            configureRateLimiting(
                rateLimitConfig = rateLimitConfig,
                rateLimitStore =
                    InMemoryRateLimitStore(
                        keyBuilder = DefaultCacheKeyBuilder("mc", environment),
                        clockProvider = MutableClock(),
                    ),
                enabled = true,
            )
            configureSecurity(tokenService)

            routing {
                get("/health/live") {
                    call.respond(HttpStatusCode.OK, mapOf("status" to "UP"))
                }

                rateLimit(RateLimitNames.PUBLIC_BOOTSTRAP) {
                    get("/v1/bootstrap/config") {
                        call.respond(HttpStatusCode.OK, mapOf("ok" to "true"))
                    }
                }

                authenticate(AUTH_JWT) {
                    rateLimit(RateLimitNames.API_AUTHENTICATED) {
                        get("/protected") {
                            val principal = requireNotNull(call.principal<AuthenticatedUserPrincipal>())
                            call.respond(
                                HttpStatusCode.OK,
                                ProtectedEchoResponse(userId = principal.userId, tokenId = principal.tokenId),
                            )
                        }
                    }
                    rateLimit(RateLimitNames.API_MUTATIONS) {
                        post("/protected/mutate") {
                            call.respond(HttpStatusCode.OK, mapOf("mutated" to "true"))
                        }
                    }
                    rateLimit(RateLimitNames.AUTH_STRICT) {
                        post("/protected/strict") {
                            call.respond(HttpStatusCode.OK, mapOf("strict" to "true"))
                        }
                    }
                }

                post("/test/json") {
                    val payload = call.receive<StrictJsonPayload>()
                    call.respond(HttpStatusCode.OK, payload)
                }

                get("/test/domain-error") {
                    throw BackendDomainException(
                        errorCode = ApiErrorCode.CONFLICT_DELETE_WINS,
                        httpStatus = 409,
                        message = "Item was already deleted.",
                        retryable = false,
                        details = mapOf("cardId" to "card-99"),
                    )
                }

                get("/test/sql-error") {
                    throw SQLException(
                        "ERROR: duplicate key value violates unique constraint \"uq_room_members\" on table room_members column encrypted_envelope",
                        "23505",
                    )
                }
            }
        }

        describe("JWT Authentication plugin (auth-jwt)") {
            it("returns 401 JSON envelope when Authorization header is missing, expired, tampered, or wrong typ") {
                val clock = MutableClock()
                val tokenService = JwtTokenService(jwtConfig, clock, fixedId("jti-sec-1"))
                val validToken = tokenService.generateToken(userId = "user-99", expiresInSeconds = 60L)

                testApplication {
                    application { installTestSecurityStack(tokenService) }

                    // 1. Missing Authorization header
                    val missingRes = client.get("/protected")
                    missingRes.status shouldBe HttpStatusCode.Unauthorized
                    val missingErr = json.decodeFromString<StandardErrorResponse>(missingRes.bodyAsText())
                    missingErr.code shouldBe StandardErrorCodes.UNAUTHORIZED
                    missingErr.requestId.shouldNotBeNull()

                    // 2. Valid token -> 200 OK with principal
                    val okRes =
                        client.get("/protected") {
                            header(HttpHeaders.Authorization, "Bearer $validToken")
                        }
                    okRes.status shouldBe HttpStatusCode.OK
                    val echo = json.decodeFromString<ProtectedEchoResponse>(okRes.bodyAsText())
                    echo shouldBe ProtectedEchoResponse(userId = "user-99", tokenId = "jti-sec-1")

                    // 3. Tampered / other-secret token -> 401 JSON
                    val forgedToken =
                        JwtTokenService(
                            jwtConfig.copy(secret = "another-secret-with-at-least-32-bytes-len"),
                            clock,
                            fixedId("jti-forged"),
                        ).generateToken(userId = "user-99")
                    val forgedRes =
                        client.get("/protected") {
                            header(HttpHeaders.Authorization, "Bearer $forgedToken")
                        }
                    forgedRes.status shouldBe HttpStatusCode.Unauthorized
                    json.decodeFromString<StandardErrorResponse>(forgedRes.bodyAsText()).code shouldBe
                        StandardErrorCodes.UNAUTHORIZED

                    // 4. Non-access token typ -> 401 JSON
                    val refreshToken =
                        JWT
                            .create()
                            .withJWTId("jti-refresh")
                            .withIssuer(jwtConfig.issuer)
                            .withAudience(jwtConfig.audience)
                            .withSubject("user-99")
                            .withClaim(DefaultJwtTokenService.CLAIM_TOKEN_TYPE, "refresh")
                            .withIssuedAt(Instant.ofEpochMilli(clock.nowEpochMillis()))
                            .withExpiresAt(Instant.ofEpochMilli(clock.nowEpochMillis()).plusSeconds(120L))
                            .sign(Algorithm.HMAC256(jwtSecret.encodeToByteArray()))
                    val refreshRes =
                        client.get("/protected") {
                            header(HttpHeaders.Authorization, "Bearer $refreshToken")
                        }
                    refreshRes.status shouldBe HttpStatusCode.Unauthorized
                    json.decodeFromString<StandardErrorResponse>(refreshRes.bodyAsText()).code shouldBe
                        StandardErrorCodes.UNAUTHORIZED

                    // 5. Expired token via deterministic clock advance -> 401 JSON
                    clock.advanceSeconds(65L)
                    val expiredRes =
                        client.get("/protected") {
                            header(HttpHeaders.Authorization, "Bearer $validToken")
                        }
                    expiredRes.status shouldBe HttpStatusCode.Unauthorized
                    val expiredErr = json.decodeFromString<StandardErrorResponse>(expiredRes.bodyAsText())
                    expiredErr.code shouldBe StandardErrorCodes.UNAUTHORIZED
                    expiredErr.requestId.shouldNotBeNull()
                }
            }
        }

        describe("HttpSecurity plugin (CORS + DefaultHeaders + ForwardedHeaders)") {
            it("allows configured origins on OPTIONS preflight, blocks unknown origins, and attaches defensive headers") {
                val tokenService = JwtTokenService(jwtConfig, MutableClock(), fixedId("jti-cors"))

                testApplication {
                    application {
                        installTestSecurityStack(
                            tokenService = tokenService,
                            corsConfig = CorsConfig(listOf("http://localhost:3000")),
                        )
                    }

                    val allowedPreflight =
                        client.options("/v1/bootstrap/config") {
                            header(HttpHeaders.Origin, "http://localhost:3000")
                            header(HttpHeaders.AccessControlRequestMethod, "GET")
                            header(HttpHeaders.AccessControlRequestHeaders, "Authorization, X-Request-Id, Idempotency-Key")
                        }
                    allowedPreflight.status shouldBe HttpStatusCode.OK
                    allowedPreflight.headers[HttpHeaders.AccessControlAllowOrigin] shouldBe "http://localhost:3000"

                    val blockedPreflight =
                        client.options("/v1/bootstrap/config") {
                            header(HttpHeaders.Origin, "https://evil.example.com")
                            header(HttpHeaders.AccessControlRequestMethod, "GET")
                        }
                    blockedPreflight.headers[HttpHeaders.AccessControlAllowOrigin].shouldBeNull()

                    val getRes =
                        client.get("/health/live") {
                            header(HttpHeaders.Origin, "http://localhost:3000")
                        }
                    getRes.status shouldBe HttpStatusCode.OK
                    getRes.headers["X-Content-Type-Options"] shouldBe "nosniff"
                    getRes.headers["X-Frame-Options"] shouldBe "DENY"
                    getRes.headers["Referrer-Policy"] shouldBe "no-referrer"
                    getRes.headers["Permissions-Policy"] shouldBe "geolocation=(), microphone=(), camera=()"
                    getRes.headers[HttpHeaders.CacheControl] shouldBe "no-store"
                    getRes.headers[REQUEST_ID_HEADER].shouldNotBeNull()
                }
            }

            it("rejects wildcard '*' CORS origin in PRODUCTION") {
                shouldThrow<IllegalStateException> {
                    testApplication {
                        application {
                            configureHttpSecurity(
                                environment = AppEnvironment.PRODUCTION,
                                corsConfig = CorsConfig(listOf("*")),
                            )
                        }
                        client.get("/health/live")
                    }
                }
            }
        }

        describe("RateLimiting plugin") {
            it("returns 429 JSON AppError with Retry-After when quota is exceeded while /health/live stays 200") {
                val tokenService = JwtTokenService(jwtConfig, MutableClock(), fixedId("jti-rl"))

                testApplication {
                    application {
                        installTestSecurityStack(
                            tokenService = tokenService,
                            rateLimitConfig =
                                RateLimitConfig(
                                    defaultRequestsPerMinute = 2,
                                    authRequestsPerMinute = 2,
                                    mutationsRequestsPerMinute = 2,
                                    publicBootstrapRequestsPerMinute = 2,
                                    refillPeriodSeconds = 60L,
                                ),
                        )
                    }

                    client.get("/v1/bootstrap/config").status shouldBe HttpStatusCode.OK
                    client.get("/v1/bootstrap/config").status shouldBe HttpStatusCode.OK

                    val limited = client.get("/v1/bootstrap/config")
                    limited.status shouldBe HttpStatusCode.TooManyRequests
                    limited.headers[ApiHeaders.RETRY_AFTER].shouldNotBeNull()
                    val error = json.decodeFromString<StandardErrorResponse>(limited.bodyAsText())
                    error.code shouldBe StandardErrorCodes.RATE_LIMIT_EXCEEDED
                    error.category shouldBe ErrorCategory.RATE_LIMIT
                    error.retryAfterSeconds.shouldNotBeNull()
                    error.requestId.shouldNotBeNull()

                    // Health probes must never be throttled
                    repeat(5) {
                        client.get("/health/live").status shouldBe HttpStatusCode.OK
                    }
                }
            }

            it("separates API_AUTHENTICATED, API_MUTATIONS, and AUTH_STRICT buckets and keys AUTH_STRICT by JWT userId") {
                val clock = MutableClock()
                val tokenService = JwtTokenService(jwtConfig, clock, fixedId("jti-rl-buckets"))
                val userAToken = tokenService.generateToken(userId = "user-A")
                val userBToken = tokenService.generateToken(userId = "user-B")

                testApplication {
                    application {
                        installTestSecurityStack(
                            tokenService = tokenService,
                            rateLimitConfig =
                                RateLimitConfig(
                                    defaultRequestsPerMinute = 3,
                                    authRequestsPerMinute = 1,
                                    mutationsRequestsPerMinute = 2,
                                    publicBootstrapRequestsPerMinute = 2,
                                    refillPeriodSeconds = 60L,
                                ),
                        )
                    }

                    // AUTH_STRICT (1 rpm) keyed by userId: user-A hits 429 on 2nd call, user-B still allowed on same IP
                    client
                        .post("/protected/strict") {
                            header(HttpHeaders.Authorization, "Bearer $userAToken")
                        }.status shouldBe HttpStatusCode.OK
                    client
                        .post("/protected/strict") {
                            header(HttpHeaders.Authorization, "Bearer $userAToken")
                        }.status shouldBe HttpStatusCode.TooManyRequests
                    client
                        .post("/protected/strict") {
                            header(HttpHeaders.Authorization, "Bearer $userBToken")
                        }.status shouldBe HttpStatusCode.OK

                    // API_MUTATIONS (2 rpm) independent from AUTH_STRICT and API_AUTHENTICATED
                    client
                        .post("/protected/mutate") {
                            header(HttpHeaders.Authorization, "Bearer $userAToken")
                        }.status shouldBe HttpStatusCode.OK
                    client
                        .post("/protected/mutate") {
                            header(HttpHeaders.Authorization, "Bearer $userAToken")
                        }.status shouldBe HttpStatusCode.OK
                    client
                        .post("/protected/mutate") {
                            header(HttpHeaders.Authorization, "Bearer $userAToken")
                        }.status shouldBe HttpStatusCode.TooManyRequests

                    // API_AUTHENTICATED (3 rpm) still has full quota for user-A
                    repeat(3) {
                        client
                            .get("/protected") {
                                header(HttpHeaders.Authorization, "Bearer $userAToken")
                            }.status shouldBe HttpStatusCode.OK
                    }
                    client
                        .get("/protected") {
                            header(HttpHeaders.Authorization, "Bearer $userAToken")
                        }.status shouldBe HttpStatusCode.TooManyRequests
                }
            }
        }

        describe("StatusPages plugin") {
            it("maps BackendDomainException, malformed JSON (400), SQLException (500 without leakage), 404 and 405 uniformly") {
                val tokenService = JwtTokenService(jwtConfig, MutableClock(), fixedId("jti-sp"))

                testApplication {
                    application { installTestSecurityStack(tokenService) }

                    // 1. BackendDomainException -> exact status + code + details + requestId
                    val domainRes =
                        client.get("/test/domain-error") {
                            header(REQUEST_ID_HEADER, "req-domain-1")
                        }
                    domainRes.status shouldBe HttpStatusCode.Conflict
                    val domainErr = json.decodeFromString<StandardErrorResponse>(domainRes.bodyAsText())
                    domainErr.code shouldBe ApiErrorCode.CONFLICT_DELETE_WINS.name
                    domainErr.category shouldBe ErrorCategory.CONFLICT
                    domainErr.message shouldBe "Item was already deleted."
                    domainErr.details["cardId"] shouldBe "card-99"
                    domainErr.requestId shouldBe "req-domain-1"

                    // 2. Malformed JSON -> 400 Bad Request without serialization internals
                    val badJsonRes =
                        client.post("/test/json") {
                            contentType(ContentType.Application.Json)
                            setBody("""{"name": "ok", "count": "not-an-int"}""")
                        }
                    badJsonRes.status shouldBe HttpStatusCode.BadRequest
                    val badJsonBody = badJsonRes.bodyAsText()
                    val badJsonErr = json.decodeFromString<StandardErrorResponse>(badJsonBody)
                    badJsonErr.code shouldBe ApiErrorCode.INVALID_PAYLOAD.name
                    badJsonErr.category shouldBe ErrorCategory.VALIDATION
                    badJsonErr.requestId.shouldNotBeNull()
                    badJsonBody shouldNotContain "kotlinx.serialization"
                    badJsonBody shouldNotContain "StrictJsonPayload"

                    // 3. Simulated SQLException (23505) -> mapped via SqlExceptionMapper with ZERO table/column/SQL leakage
                    val sqlRes =
                        client.get("/test/sql-error") {
                            header(REQUEST_ID_HEADER, "req-sql-1")
                        }
                    sqlRes.status shouldBe HttpStatusCode.Conflict
                    val sqlBody = sqlRes.bodyAsText()
                    val sqlErr = json.decodeFromString<StandardErrorResponse>(sqlBody)
                    sqlErr.code shouldBe StandardErrorCodes.IDEMPOTENCY_CONFLICT
                    sqlErr.category shouldBe ErrorCategory.CONFLICT
                    sqlErr.requestId shouldBe "req-sql-1"
                    sqlBody shouldNotContain "room_members"
                    sqlBody shouldNotContain "encrypted_envelope"
                    sqlBody shouldNotContain "uq_room_members"
                    sqlBody shouldNotContain "23505"

                    // 4. 404 Not Found -> StandardErrorResponse
                    val notFoundRes = client.get("/does-not-exist")
                    notFoundRes.status shouldBe HttpStatusCode.NotFound
                    json.decodeFromString<StandardErrorResponse>(notFoundRes.bodyAsText()).code shouldBe
                        StandardErrorCodes.NOT_FOUND

                    // 5. 405 Method Not Allowed -> StandardErrorResponse
                    val methodNotAllowedRes = client.post("/health/live")
                    methodNotAllowedRes.status shouldBe HttpStatusCode.MethodNotAllowed
                    json.decodeFromString<StandardErrorResponse>(methodNotAllowedRes.bodyAsText()).code shouldBe
                        ApiErrorCode.INVALID_PAYLOAD.name
                }
            }
        }
    })
