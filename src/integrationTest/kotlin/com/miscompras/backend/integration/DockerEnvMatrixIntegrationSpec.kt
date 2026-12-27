package com.miscompras.backend.integration

import ch.qos.logback.classic.AsyncAppender
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.LoggerContext
import ch.qos.logback.classic.encoder.JsonEncoder
import ch.qos.logback.classic.joran.JoranConfigurator
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.classic.spi.LoggingEvent
import ch.qos.logback.core.ConsoleAppender
import com.miscompras.backend.config.DefaultEnvConfigLoader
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
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import java.net.InetSocketAddress
import java.util.UUID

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
                        "FLAGS_CACHE_ENABLED" to "true",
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
    })
