package com.miscompras.backend.integration

import com.miscompras.backend.contracts.common.ClockProvider
import com.miscompras.backend.contracts.common.IdGenerator
import com.miscompras.backend.contracts.config.AppConfig
import com.miscompras.backend.contracts.config.AppEnvironment
import com.miscompras.backend.contracts.config.CorsConfig
import com.miscompras.backend.contracts.config.DatabaseEngineConfig
import com.miscompras.backend.contracts.config.JwtConfig
import com.miscompras.backend.contracts.config.PaginationLimitsConfig
import com.miscompras.backend.contracts.config.RateLimitConfig
import com.miscompras.backend.contracts.config.RedisConfig
import com.miscompras.backend.contracts.config.SseConfig
import com.miscompras.backend.infrastructure.db.DefaultDatabaseFactory
import com.miscompras.backend.infrastructure.db.DefaultFlywayMigrationRunner
import com.miscompras.backend.infrastructure.db.tables.RoomsTable
import com.miscompras.backend.infrastructure.security.DefaultJwtTokenService
import com.miscompras.backend.module
import com.miscompras.core.contracts.ApiHeaders
import com.miscompras.core.contracts.ApiRoutes
import com.miscompras.core.contracts.CardResponse
import com.miscompras.core.contracts.CreateCardPayloadRequest
import com.miscompras.core.contracts.CreateRoomRequest
import com.miscompras.core.contracts.RoomResponse
import com.miscompras.core.contracts.UpdateCardPayloadRequest
import com.miscompras.core.contracts.domain.EnvelopePolicyConfig
import com.miscompras.core.models.DefaultEncryptionAlgorithms
import com.miscompras.core.models.EncryptedEnvelope
import com.miscompras.core.models.RoomLifecycleMode
import com.miscompras.core.models.createCoreJson
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import io.ktor.client.request.header
import io.ktor.client.request.patch
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import kotlinx.serialization.encodeToString
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger

class SupabasePoolerPrepareThresholdIntegrationSpec :
    DescribeSpec({
        val json = createCoreJson()
        val postgres = IntegrationContainersSupport.createPostgresContainer()
        val jwtSecret = "supabase-prepare-threshold-regression-secret-32+"

        fun withPrepareThresholdZero(jdbcUrl: String): String {
            val separator = if (jdbcUrl.contains('?')) "&" else "?"
            return "$jdbcUrl${separator}prepareThreshold=0"
        }

        fun sampleEnvelope(tag: String) =
            EncryptedEnvelope(
                keyVersion = 1,
                algorithm = DefaultEncryptionAlgorithms.AES_256_GCM,
                nonce = "nonce-$tag",
                ciphertext = "cipher-$tag",
                byteLength = 32,
                schemaVersion = 1,
            )

        beforeSpec {
            postgres.start()
        }

        afterSpec {
            postgres.stop()
        }

        describe("PostgreSQL 17 with prepareThreshold=0 and dedicated FLYWAY_DATABASE_URL") {
            it("runs Flyway on dedicated URL and handles SELECT FOR UPDATE and optimistic locking without prepared-statement errors") {
                val txPoolerUrl = withPrepareThresholdZero(postgres.jdbcUrl)
                val sessionPoolerUrl = postgres.jdbcUrl

                val dbConfig =
                    DatabaseEngineConfig.Postgres(
                        primaryUrl = txPoolerUrl,
                        user = postgres.username,
                        password = postgres.password,
                        maxPoolSize = 5,
                        flywayUrl = sessionPoolerUrl,
                    )

                // Verify dedicated Flyway pool + SELECT ... FOR UPDATE on prepareThreshold=0
                val factory = DefaultDatabaseFactory(dbConfig, ::DefaultFlywayMigrationRunner)
                try {
                    factory.init()
                    val lockedRows =
                        factory.execute {
                            RoomsTable
                                .selectAll()
                                .where { RoomsTable.id eq "non-existent-room" }
                                .forUpdate()
                                .toList()
                                .size
                        }
                    lockedRows shouldBe 0
                } finally {
                    factory.close()
                }

                // Verify full Ktor room/card mutations and optimistic locking conflict on prepareThreshold=0
                val appConfig =
                    AppConfig(
                        environment = AppEnvironment.DEV,
                        port = 8080,
                        logLevel = "INFO",
                        database = dbConfig,
                        redis = RedisConfig(enabled = false),
                        jwt =
                            JwtConfig(
                                secret = jwtSecret,
                                issuer = "miscompras-pooler-test",
                                audience = "miscompras-api",
                                expirationSeconds = 3_600L,
                            ),
                        cors = CorsConfig(listOf("http://localhost:3000")),
                        rateLimit =
                            RateLimitConfig(
                                defaultRequestsPerMinute = 200,
                                authRequestsPerMinute = 20,
                                mutationsRequestsPerMinute = 200,
                                publicBootstrapRequestsPerMinute = 60,
                            ),
                        envelopePolicy = EnvelopePolicyConfig(maxPayloadBytes = 8_192, maxMediaBlobBytes = 1_048_576L),
                        pagination = PaginationLimitsConfig(defaultPageSize = 50, maxPageSize = 100, maxOfflineMutationsBatch = 50),
                        sse = SseConfig(heartbeatIntervalSeconds = 1L, replayPageLimit = 50),
                    )

                val clock =
                    object : ClockProvider {
                        override fun nowEpochMillis(): Long = System.currentTimeMillis()

                        override fun nowIsoUtc(): String = Instant.now().toString()
                    }
                val idGen =
                    object : IdGenerator {
                        private val seq = AtomicInteger(1)

                        override fun nextId(): String = "pooler-${seq.getAndIncrement()}"
                    }
                val token = DefaultJwtTokenService(appConfig.jwt, clock, idGen).generateToken(userId = "pooler-owner")

                testApplication {
                    application {
                        module(appConfig = appConfig, initializeInfrastructure = true)
                    }

                    val createRoomRes =
                        client.post(ApiRoutes.ROOMS) {
                            header(HttpHeaders.Authorization, "Bearer $token")
                            header(ApiHeaders.IDEMPOTENCY_KEY, "pooler-room-1")
                            contentType(ContentType.Application.Json)
                            setBody(
                                json.encodeToString(
                                    CreateRoomRequest(
                                        lifecycleMode = RoomLifecycleMode.PERMANENT,
                                        encryptedMetadata = sampleEnvelope("pooler-room"),
                                        ownerEncryptedMemberKey = "owner-key-pooler",
                                    ),
                                ),
                            )
                        }
                    createRoomRes.status shouldBe HttpStatusCode.Created
                    val roomId = json.decodeFromString<RoomResponse>(createRoomRes.bodyAsText()).room.id

                    val createCardRes =
                        client.post("/v1/rooms/$roomId/cards") {
                            header(HttpHeaders.Authorization, "Bearer $token")
                            header(ApiHeaders.IDEMPOTENCY_KEY, "pooler-card-1")
                            contentType(ContentType.Application.Json)
                            setBody(json.encodeToString(CreateCardPayloadRequest(sampleEnvelope("pooler-card-v1"))))
                        }
                    createCardRes.status shouldBe HttpStatusCode.Created
                    val card = json.decodeFromString<CardResponse>(createCardRes.bodyAsText()).card

                    val updateOkRes =
                        client.patch("/v1/rooms/$roomId/cards/${card.id}") {
                            header(HttpHeaders.Authorization, "Bearer $token")
                            header(ApiHeaders.IDEMPOTENCY_KEY, "pooler-card-update-1")
                            contentType(ContentType.Application.Json)
                            setBody(
                                json.encodeToString(
                                    UpdateCardPayloadRequest(
                                        expectedVersion = card.version,
                                        encryptedEnvelope = sampleEnvelope("pooler-card-v2"),
                                    ),
                                ),
                            )
                        }
                    updateOkRes.status shouldBe HttpStatusCode.OK

                    // Stale expectedVersion -> optimistic locking 409 Conflict
                    val updateConflictRes =
                        client.patch("/v1/rooms/$roomId/cards/${card.id}") {
                            header(HttpHeaders.Authorization, "Bearer $token")
                            header(ApiHeaders.IDEMPOTENCY_KEY, "pooler-card-update-stale")
                            contentType(ContentType.Application.Json)
                            setBody(
                                json.encodeToString(
                                    UpdateCardPayloadRequest(
                                        expectedVersion = card.version,
                                        encryptedEnvelope = sampleEnvelope("pooler-card-stale"),
                                    ),
                                ),
                            )
                        }
                    updateConflictRes.status shouldBe HttpStatusCode.Conflict
                }
            }
        }
    })
