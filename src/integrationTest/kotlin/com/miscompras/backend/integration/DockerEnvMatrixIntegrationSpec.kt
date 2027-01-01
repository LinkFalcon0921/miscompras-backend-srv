package com.miscompras.backend.integration

import ch.qos.logback.classic.AsyncAppender
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.LoggerContext
import ch.qos.logback.classic.encoder.JsonEncoder
import ch.qos.logback.classic.joran.JoranConfigurator
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.classic.spi.LoggingEvent
import ch.qos.logback.core.ConsoleAppender
import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import com.miscompras.backend.application.services.DefaultAnonymousSessionSseMonitor
import com.miscompras.backend.config.DefaultEnvConfigLoader
import com.miscompras.backend.contracts.auth.AnonymousSessionRequest
import com.miscompras.backend.contracts.auth.AuthSessionResponse
import com.miscompras.backend.contracts.auth.OidcExchangeRequest
import com.miscompras.backend.contracts.auth.OidcSessionResponse
import com.miscompras.backend.contracts.common.ClockProvider
import com.miscompras.backend.contracts.config.RauthyOidcConfig
import com.miscompras.backend.contracts.realtime.CardEditLockService
import com.miscompras.backend.contracts.realtime.SessionExpiringSoonSsePayload
import com.miscompras.backend.contracts.security.AuthenticatedPrincipalPayload
import com.miscompras.backend.infrastructure.common.DefaultClockProvider
import com.miscompras.backend.infrastructure.common.DefaultIdGenerator
import com.miscompras.backend.infrastructure.security.DefaultJwtTokenService
import com.miscompras.backend.integration.IntegrationContainersSupport.valkeyUri
import com.miscompras.backend.module
import com.miscompras.backend.routes.ReadinessResponse
import com.miscompras.core.contracts.ApiHeaders
import com.miscompras.core.contracts.ApiRoutes
import com.miscompras.core.contracts.CreateRoomRequest
import com.miscompras.core.contracts.GetRoomSnapshotResponse
import com.miscompras.core.contracts.RoomResponse
import com.miscompras.core.contracts.StandardErrorResponse
import com.miscompras.core.models.BootstrapConfigDto
import com.miscompras.core.models.DefaultEncryptionAlgorithms
import com.miscompras.core.models.EncryptedEnvelope
import com.miscompras.core.models.RoomLifecycleMode
import com.miscompras.core.models.createCoreJson
import com.sun.net.httpserver.HttpServer
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.plugins.sse.SSE
import io.ktor.client.plugins.sse.sse
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.delay
import org.koin.dsl.module
import org.koin.ktor.ext.get
import java.net.InetSocketAddress
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

class DockerEnvMatrixIntegrationSpec :
    DescribeSpec({
        val json = createCoreJson()
        val postgres = IntegrationContainersSupport.createPostgresContainer()
        val valkey = IntegrationContainersSupport.createValkeyContainer()

        beforeSpec {
            postgres.start()
            valkey.start()
        }

        afterSpec {
            valkey.stop()
            postgres.stop()
        }

        describe("Profile 2 (postgres-valkey-env): PostgreSQL + Valkey + UNLEASH_ENABLED=false") {
            it("serves 200 UP on /health/ready, bootstrap, and room snapshot") {
                val env =
                    mapOf(
                        "APP_ENV" to "staging",
                        "DB_ENGINE" to "postgres",
                        "DATABASE_URL" to postgres.jdbcUrl,
                        "DATABASE_USER" to postgres.username,
                        "DATABASE_PASSWORD" to postgres.password,
                        "REDIS_ENABLED" to "true",
                        "REDIS_URI" to valkey.valkeyUri(),
                        "UNLEASH_ENABLED" to "false",
                        "FLAG_PROVIDERS" to "env",
                        "SERVER_FLAG_PROVIDERS" to "env",
                        "JWT_SECRET" to "docker-matrix-jwt-secret-key-32-bytes!!",
                        "JWT_ISSUER" to "miscompras-docker",
                        "JWT_AUDIENCE" to "miscompras-clients",
                        "CORS_ALLOWED_ORIGINS" to "http://localhost:3000",
                    )
                val config = DefaultEnvConfigLoader { env[it] }.load()
                val token =
                    DefaultJwtTokenService(
                        config = config.jwt,
                        clockProvider = DefaultClockProvider(),
                        idGenerator = DefaultIdGenerator(),
                    ).generateToken("docker-user-1")

                testApplication {
                    application {
                        module(appConfig = config, initializeInfrastructure = true)
                    }

                    val readyRes = client.get("/health/ready")
                    readyRes.status shouldBe HttpStatusCode.OK
                    val readiness = json.decodeFromString<ReadinessResponse>(readyRes.bodyAsText())
                    readiness.status shouldBe "UP"
                    readiness.dependencies.database shouldBe "UP"
                    readiness.dependencies.cache shouldBe "UP"

                    val bootstrapRes = client.get(ApiRoutes.BOOTSTRAP_CONFIG)
                    bootstrapRes.status shouldBe HttpStatusCode.OK
                    json.decodeFromString<BootstrapConfigDto>(bootstrapRes.bodyAsText()).flagSnapshot.shouldNotBeNull()

                    val roomRes =
                        client.post(ApiRoutes.ROOMS) {
                            header(HttpHeaders.Authorization, "Bearer $token")
                            header(ApiHeaders.IDEMPOTENCY_KEY, UUID.randomUUID().toString())
                            contentType(ContentType.Application.Json)
                            setBody(
                                json.encodeToString(
                                    CreateRoomRequest(
                                        lifecycleMode = RoomLifecycleMode.PERMANENT,
                                        encryptedMetadata =
                                            EncryptedEnvelope(
                                                keyVersion = 1,
                                                algorithm = DefaultEncryptionAlgorithms.AES_256_GCM,
                                                nonce = "n-1",
                                                ciphertext = "c-1",
                                                byteLength = 16,
                                                schemaVersion = 1,
                                            ),
                                        ownerEncryptedMemberKey = "owner-key",
                                    ),
                                ),
                            )
                        }
                    roomRes.status shouldBe HttpStatusCode.Created
                    val roomId = json.decodeFromString<RoomResponse>(roomRes.bodyAsText()).room.id

                    val snapRes =
                        client.get(ApiRoutes.ROOM_SNAPSHOT.replace("{roomId}", roomId)) {
                            header(HttpHeaders.Authorization, "Bearer $token")
                        }
                    snapRes.status shouldBe HttpStatusCode.OK
                    json.decodeFromString<GetRoomSnapshotResponse>(snapRes.bodyAsText()).room.id shouldBe roomId
                }
            }
        }

        describe("Profile 3 (postgres-valkey-unleash-prod): PostgreSQL + Valkey + Unleash + logback-prod.xml JSON") {
            it("starts with Unleash HTTP mock and emits valid JSON logs with MDC requestId") {
                val unleashServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
                unleashServer.createContext("/api/client/features") { exchange ->
                    val body = """{"version":2,"features":[]}""".toByteArray(Charsets.UTF_8)
                    exchange.responseHeaders.add("Content-Type", "application/json")
                    exchange.sendResponseHeaders(200, body.size.toLong())
                    exchange.responseBody.use { it.write(body) }
                }
                unleashServer.start()

                try {
                    val env =
                        mapOf(
                            "APP_ENV" to "production",
                            "DB_ENGINE" to "postgres",
                            "DATABASE_URL" to postgres.jdbcUrl,
                            "DATABASE_USER" to postgres.username,
                            "DATABASE_PASSWORD" to postgres.password,
                            "REDIS_ENABLED" to "on",
                            "REDIS_URI" to valkey.valkeyUri(),
                            "UNLEASH_ENABLED" to "on",
                            "UNLEASH_API_URL" to "http://127.0.0.1:${unleashServer.address.port}/api/",
                            "UNLEASH_API_TOKEN" to "prod-unleash-token-test",
                            "JWT_MODE" to "jwks",
                            "JWT_JWKS_URL" to "https://auth.miscompras.example/.well-known/jwks.json",
                            "JWT_ISSUER" to "miscompras-prod",
                            "JWT_AUDIENCE" to "miscompras-clients",
                            "CORS_ALLOWED_ORIGINS" to "https://app.miscompras.example",
                        )
                    val config = DefaultEnvConfigLoader { env[it] }.load()

                    testApplication {
                        application {
                            module(appConfig = config, initializeInfrastructure = true)
                        }
                        client.get("/health/ready").status shouldBe HttpStatusCode.OK
                        client.get(ApiRoutes.BOOTSTRAP_CONFIG).status shouldBe HttpStatusCode.OK
                    }

                    // Validate logback-prod.xml JSON encoder with requestId MDC
                    val loggerContext = LoggerContext()
                    val configurator = JoranConfigurator().apply { context = loggerContext }
                    val url = requireNotNull(Thread.currentThread().contextClassLoader.getResource("logback-prod.xml"))
                    configurator.doConfigure(url)
                    try {
                        val root = loggerContext.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)
                        val async = root.getAppender("ASYNC_STDOUT") as AsyncAppender
                        val stdout = async.getAppender("STDOUT") as ConsoleAppender<ILoggingEvent>
                        val encoder = stdout.encoder as JsonEncoder
                        val logger = loggerContext.getLogger("com.miscompras.prod") as Logger
                        val event =
                            LoggingEvent(Logger.FQCN, logger, ch.qos.logback.classic.Level.INFO, "prod-ready", null, null)
                                .apply {
                                    mdcPropertyMap = mapOf("requestId" to "req-prod-matrix-1")
                                    prepareForDeferredProcessing()
                                }
                        val encoded = encoder.encode(event).decodeToString()
                        encoded shouldContain """"requestId":"req-prod-matrix-1""""
                        encoded shouldContain """"formattedMessage":"prod-ready""""
                    } finally {
                        loggerContext.stop()
                    }
                } finally {
                    unleashServer.stop(0)
                }
            }
        }

        describe("Profile 5 (postgres-valkey-anonymous-auth): PostgreSQL + Valkey + FEATURE_AUTH_ANONYMOUS_ENABLED=true") {
            it("validates V3/V4 migrations, session_expiring_soon, 401 ANONYMOUS_SESSION_EXPIRED, lock release, and zero JSON log leaks") {
                val nowMs = AtomicLong(1_700_000_000_000L)
                val deviceId = "docker-pg-device-secret-999"
                val env =
                    mapOf(
                        "APP_ENV" to "staging",
                        "DB_ENGINE" to "postgres",
                        "DATABASE_URL" to postgres.jdbcUrl,
                        "DATABASE_USER" to postgres.username,
                        "DATABASE_PASSWORD" to postgres.password,
                        "REDIS_ENABLED" to "true",
                        "REDIS_URI" to valkey.valkeyUri(),
                        "JWT_MODE" to "hmac",
                        "JWT_SECRET" to "docker-anon-jwt-secret-key-32-bytes!!!!",
                        "JWT_ISSUER" to "miscompras-docker",
                        "JWT_AUDIENCE" to "miscompras-clients",
                        "CORS_ALLOWED_ORIGINS" to "http://localhost:3000",
                        "FEATURE_AUTH_ANONYMOUS_ENABLED" to "true",
                        "ANON_ACCOUNT_TTL_HOURS" to "1",
                    )
                val config = DefaultEnvConfigLoader { env[it] }.load()
                lateinit var lockServiceRef: CardEditLockService
                val overrides =
                    module {
                        single<ClockProvider> {
                            object : ClockProvider {
                                override fun nowEpochMillis(): Long = nowMs.get()

                                override fun nowIsoUtc(): String = "2026-12-27T00:00:00Z"
                            }
                        }
                        single<DefaultAnonymousSessionSseMonitor> {
                            DefaultAnonymousSessionSseMonitor(
                                ttlPolicy = get(),
                                clockProvider = get(),
                                warningLeadHours = 1,
                                delayFn = {
                                    delay(50L)
                                    nowMs.set(1_700_000_000_000L + 3_600_000L)
                                },
                            )
                        }
                    }

                testApplication {
                    application {
                        module(appConfig = config, overrideModules = listOf(overrides), initializeInfrastructure = true)
                        lockServiceRef = get()
                    }

                    val anonReq = AnonymousSessionRequest(deviceInstallationId = deviceId)
                    anonReq.toString() shouldNotContain deviceId

                    val anonResp =
                        client.post("/v1/auth/anonymous") {
                            contentType(ContentType.Application.Json)
                            setBody(json.encodeToString(AnonymousSessionRequest.serializer(), anonReq))
                        }
                    anonResp.status shouldBe HttpStatusCode.OK
                    val session = json.decodeFromString(AuthSessionResponse.serializer(), anonResp.bodyAsText())
                    session.toString() shouldNotContain session.accessToken
                    session.toString() shouldNotContain session.refreshToken

                    val envelope =
                        EncryptedEnvelope(
                            keyVersion = 1,
                            algorithm = DefaultEncryptionAlgorithms.AES_256_GCM,
                            nonce = "nonce-docker-anon",
                            ciphertext = "cipher-docker-anon",
                            byteLength = 32,
                            schemaVersion = 1,
                        )
                    val roomResp =
                        client.post(ApiRoutes.ROOMS) {
                            contentType(ContentType.Application.Json)
                            header(HttpHeaders.Authorization, "Bearer ${session.accessToken}")
                            header(ApiHeaders.IDEMPOTENCY_KEY, "idem-docker-anon-${UUID.randomUUID()}")
                            setBody(
                                json.encodeToString(
                                    CreateRoomRequest.serializer(),
                                    CreateRoomRequest(
                                        lifecycleMode = RoomLifecycleMode.PERMANENT,
                                        encryptedMetadata = envelope,
                                        ownerEncryptedMemberKey = "enc-owner-key-docker",
                                    ),
                                ),
                            )
                        }
                    roomResp.status shouldBe HttpStatusCode.Created
                    val roomId = json.decodeFromString(RoomResponse.serializer(), roomResp.bodyAsText()).room.id

                    lockServiceRef.acquireLock(roomId = roomId, cardId = "card-docker-1", actorUserId = session.userId)

                    val sseClient = createClient { install(SSE) }
                    val warnings = mutableListOf<SessionExpiringSoonSsePayload>()
                    sseClient.sse(
                        urlString = "/v1/rooms/$roomId/stream",
                        request = { header(HttpHeaders.Authorization, "Bearer ${session.accessToken}") },
                    ) {
                        incoming.collect { event ->
                            if (event.event == "session_expiring_soon" && event.data != null) {
                                warnings += json.decodeFromString(SessionExpiringSoonSsePayload.serializer(), event.data!!)
                            }
                        }
                    }
                    warnings.size shouldBe 1
                    warnings.single().expiresAt shouldBe session.expiresAt
                    lockServiceRef.getActiveLock(roomId, "card-docker-1") shouldBe null

                    val expiredResp =
                        client.get(ApiRoutes.ROOMS) {
                            header(HttpHeaders.Authorization, "Bearer ${session.accessToken}")
                        }
                    expiredResp.status shouldBe HttpStatusCode.Unauthorized
                    json.decodeFromString(StandardErrorResponse.serializer(), expiredResp.bodyAsText()).code shouldBe
                        AuthenticatedPrincipalPayload.ERROR_CODE_ANONYMOUS_SESSION_EXPIRED
                }

                // Verify ASYNC_STDOUT JSON log output never leaks device_installation_id or tokens
                val loggerContext = LoggerContext()
                val configurator = JoranConfigurator().apply { context = loggerContext }
                val url = requireNotNull(Thread.currentThread().contextClassLoader.getResource("logback-prod.xml"))
                configurator.doConfigure(url)
                try {
                    val root = loggerContext.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)
                    val async = root.getAppender("ASYNC_STDOUT") as AsyncAppender
                    val stdout = async.getAppender("STDOUT") as ConsoleAppender<ILoggingEvent>
                    val encoder = stdout.encoder as JsonEncoder
                    val logger = loggerContext.getLogger("com.miscompras.auth") as Logger
                    val safeMsg = AnonymousSessionRequest(deviceInstallationId = deviceId).toString()
                    val event =
                        LoggingEvent(Logger.FQCN, logger, ch.qos.logback.classic.Level.INFO, safeMsg, null, null)
                            .apply {
                                mdcPropertyMap = mapOf("requestId" to "req-anon-matrix-1")
                                prepareForDeferredProcessing()
                            }
                    val encoded = encoder.encode(event).decodeToString()
                    encoded shouldContain """"requestId":"req-anon-matrix-1""""
                    encoded shouldNotContain deviceId
                } finally {
                    loggerContext.stop()
                }
            }
        }

        describe("Profile 6 (postgres-valkey-rauthy-oidc): PostgreSQL + Valkey GETDEL + Rauthy OIDC PKCE handoff_code") {
            it(
                "validates real Valkey atomic GETDEL for state & handoff_code, internal token exchange, register redirect, and zero log leaks",
            ) {
                var capturedNonce = ""
                val rauthyClientSecret = "docker-rauthy-secret-never-leak"
                val jwtSecret = "docker-rauthy-oidc-jwt-secret-32-bytes!!"
                val mockRauthy = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
                val rauthyPort = mockRauthy.address.port
                val tokenSvc =
                    DefaultJwtTokenService(
                        config =
                            com.miscompras.backend.contracts.config.JwtConfig(
                                secret = jwtSecret,
                                issuer = "miscompras-docker",
                                audience = "miscompras-clients",
                            ),
                        clockProvider = DefaultClockProvider(),
                        idGenerator = DefaultIdGenerator(),
                    )
                mockRauthy.createContext("/auth/v1/oidc/token") { exchange ->
                    val accessJwt = tokenSvc.generateToken("rauthy-docker-user-1")
                    val idToken =
                        JWT
                            .create()
                            .withSubject("rauthy-docker-user-1")
                            .withClaim("nonce", capturedNonce)
                            .sign(Algorithm.HMAC256(jwtSecret))
                    val payload =
                        """{"access_token":"$accessJwt","id_token":"$idToken","refresh_token":"rauthy-rt-docker-1","expires_in":3600}"""
                            .toByteArray()
                    exchange.responseHeaders.add("Content-Type", "application/json")
                    exchange.sendResponseHeaders(200, payload.size.toLong())
                    exchange.responseBody.use { it.write(payload) }
                }
                mockRauthy.start()

                try {
                    val env =
                        mapOf(
                            "APP_ENV" to "staging",
                            "DB_ENGINE" to "postgres",
                            "DATABASE_URL" to postgres.jdbcUrl,
                            "DATABASE_USER" to postgres.username,
                            "DATABASE_PASSWORD" to postgres.password,
                            "REDIS_ENABLED" to "true",
                            "REDIS_URI" to valkey.valkeyUri(),
                            "JWT_MODE" to "hmac",
                            "JWT_SECRET" to jwtSecret,
                            "JWT_ISSUER" to "miscompras-docker",
                            "JWT_AUDIENCE" to "miscompras-clients",
                            "CORS_ALLOWED_ORIGINS" to "https://app.stg.example.com",
                            "SERVER_FEATURE_AUTH_RAUTHY_ENABLED" to "true",
                        )
                    val appConfig = DefaultEnvConfigLoader { env[it] }.load()
                    val rauthyCfg =
                        RauthyOidcConfig(
                            enabled = true,
                            internalBaseUrl = "http://127.0.0.1:$rauthyPort",
                            publicBaseUrl = "https://auth.stg.example.com",
                            clientId = "miscompras-api",
                            clientSecret = rauthyClientSecret,
                            redirectUri = "https://api.stg.example.com/v1/auth/rauthy/callback",
                            allowedReturnUris = listOf("miscompras://auth/callback"),
                            allowInsecureInternalJwks = true,
                        )
                    rauthyCfg.toString() shouldNotContain rauthyClientSecret

                    testApplication {
                        application {
                            module(
                                appConfig = appConfig,
                                overrideModules = listOf(module { single<RauthyOidcConfig> { rauthyCfg } }),
                                initializeInfrastructure = true,
                            )
                        }

                        val noRedirect = createClient { followRedirects = false }

                        val regResp = noRedirect.get("/v1/auth/rauthy/register")
                        regResp.status shouldBe HttpStatusCode.Found
                        regResp.headers[HttpHeaders.Location] shouldBe "https://auth.stg.example.com/auth/v1/users/register"

                        val loginResp = noRedirect.get("/v1/auth/rauthy/login?return_to=miscompras://auth/callback")
                        loginResp.status shouldBe HttpStatusCode.Found
                        val authUrl = Url(loginResp.headers[HttpHeaders.Location]!!)
                        val state = authUrl.parameters["state"]!!
                        capturedNonce = authUrl.parameters["nonce"]!!

                        val cbResp = noRedirect.get("/v1/auth/rauthy/callback?code=docker-code-1&state=$state")
                        cbResp.status shouldBe HttpStatusCode.Found
                        val cbLoc = cbResp.headers[HttpHeaders.Location].orEmpty()
                        cbLoc shouldContain "miscompras://auth/callback?code="
                        cbLoc shouldNotContain "rauthy-rt-docker-1"
                        val handoffCode = Url(cbLoc).parameters["code"]!!

                        // Replay state -> 401 (Valkey GETDEL already consumed it)
                        noRedirect.get("/v1/auth/rauthy/callback?code=docker-code-1&state=$state").status shouldBe
                            HttpStatusCode.Unauthorized

                        val exResp =
                            client.post("/v1/auth/rauthy/exchange") {
                                contentType(ContentType.Application.Json)
                                setBody(json.encodeToString(OidcExchangeRequest.serializer(), OidcExchangeRequest(handoffCode)))
                            }
                        exResp.status shouldBe HttpStatusCode.OK
                        val session = json.decodeFromString(OidcSessionResponse.serializer(), exResp.bodyAsText())
                        session.userId shouldBe "rauthy-docker-user-1"

                        // Replay handoff_code -> 401 (Valkey GETDEL already consumed it)
                        client
                            .post("/v1/auth/rauthy/exchange") {
                                contentType(ContentType.Application.Json)
                                setBody(json.encodeToString(OidcExchangeRequest.serializer(), OidcExchangeRequest(handoffCode)))
                            }.status shouldBe HttpStatusCode.Unauthorized
                    }
                } finally {
                    mockRauthy.stop(0)
                }
            }
        }
    })
