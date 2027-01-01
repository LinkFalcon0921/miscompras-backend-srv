package com.miscompras.backend.integration

import com.miscompras.backend.contracts.config.AppConfig
import com.miscompras.backend.contracts.config.AppEnvironment
import com.miscompras.backend.contracts.config.CorsConfig
import com.miscompras.backend.contracts.config.DatabaseEngineConfig
import com.miscompras.backend.contracts.config.FeatureFlagKeys
import com.miscompras.backend.contracts.config.JwtConfig
import com.miscompras.backend.contracts.config.RateLimitConfig
import com.miscompras.backend.contracts.config.RedisConfig
import com.miscompras.backend.infrastructure.common.DefaultClockProvider
import com.miscompras.backend.infrastructure.common.DefaultIdGenerator
import com.miscompras.backend.infrastructure.security.DefaultJwtTokenService
import com.miscompras.backend.module
import com.miscompras.core.contracts.ApiHeaders
import com.miscompras.core.contracts.ApiRoutes
import com.miscompras.core.contracts.CardResponse
import com.miscompras.core.contracts.CreateCardPayloadRequest
import com.miscompras.core.contracts.CreateInviteRequest
import com.miscompras.core.contracts.CreateRoomRequest
import com.miscompras.core.contracts.CreateSettlementRequest
import com.miscompras.core.contracts.CreatedInviteResponse
import com.miscompras.core.contracts.GetRoomSnapshotResponse
import com.miscompras.core.contracts.RedeemInviteRequest
import com.miscompras.core.contracts.RoomResponse
import com.miscompras.core.contracts.StandardErrorCodes
import com.miscompras.core.contracts.StandardErrorResponse
import com.miscompras.core.models.DefaultEncryptionAlgorithms
import com.miscompras.core.models.EncryptedEnvelope
import com.miscompras.core.models.RoomLifecycleMode
import com.miscompras.core.models.createCoreJson
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.longs.shouldBeGreaterThan
import io.kotest.matchers.longs.shouldBeGreaterThanOrEqual
import io.kotest.matchers.shouldBe
import io.ktor.client.request.delete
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
import java.util.UUID

class RoomSnapshotPostgresIntegrationSpec :
    DescribeSpec({
        val json = createCoreJson()
        val postgres = IntegrationContainersSupport.createPostgresContainer()
        val jwtSecret = "phase-4-snapshot-postgres-test-secret-32+"

        fun sampleEnvelope(tag: String) =
            EncryptedEnvelope(
                keyVersion = 1,
                algorithm = DefaultEncryptionAlgorithms.AES_256_GCM,
                nonce = "nonce-$tag",
                ciphertext = "cipher-$tag",
                byteLength = 32,
                schemaVersion = 1,
            )

        fun issueToken(userId: String): String =
            DefaultJwtTokenService(
                config = JwtConfig(secret = jwtSecret, issuer = "issuer", audience = "audience"),
                clockProvider = DefaultClockProvider(),
                idGenerator = DefaultIdGenerator(),
            ).generateToken(userId = userId)

        beforeSpec {
            postgres.start()
        }

        afterSpec {
            postgres.stop()
        }

        describe("GET /v1/rooms/{roomId}/snapshot on PostgreSQL (REPEATABLE_READ)") {
            it("returns consistent point-in-time snapshot, handles includeDeleted, 403, 404, and 401") {
                val config =
                    AppConfig(
                        environment = AppEnvironment.STAGING,
                        port = 8080,
                        logLevel = "INFO",
                        database =
                            DatabaseEngineConfig.Postgres(
                                primaryUrl = postgres.jdbcUrl,
                                user = postgres.username,
                                password = postgres.password,
                            ),
                        redis = RedisConfig(enabled = false),
                        jwt = JwtConfig(secret = jwtSecret, issuer = "issuer", audience = "audience"),
                        cors = CorsConfig(listOf("https://app.miscompras.example.com")),
                        rateLimit = RateLimitConfig(defaultRequestsPerMinute = 200),
                        featureFlags =
                            mapOf(
                                FeatureFlagKeys.RATE_LIMIT_ENABLED.propertyKey.lowercase() to false,
                                FeatureFlagKeys.CACHE_ENABLED.propertyKey.lowercase() to false,
                            ),
                    )

                val ownerToken = issueToken("pg-owner")
                val memberToken = issueToken("pg-member")
                val outsiderToken = issueToken("pg-outsider")

                testApplication {
                    application {
                        module(appConfig = config, initializeInfrastructure = true)
                    }

                    // 401 unauthenticated
                    client.get(ApiRoutes.ROOM_SNAPSHOT.replace("{roomId}", "any")).status shouldBe
                        HttpStatusCode.Unauthorized

                    // Create room + invite + member + 2 cards (1 deleted) + 2 settlements
                    val roomId =
                        json
                            .decodeFromString<RoomResponse>(
                                client
                                    .post(ApiRoutes.ROOMS) {
                                        header(HttpHeaders.Authorization, "Bearer $ownerToken")
                                        header(ApiHeaders.IDEMPOTENCY_KEY, UUID.randomUUID().toString())
                                        contentType(ContentType.Application.Json)
                                        setBody(
                                            json.encodeToString(
                                                CreateRoomRequest(
                                                    lifecycleMode = RoomLifecycleMode.PERMANENT,
                                                    encryptedMetadata = sampleEnvelope("pg-room"),
                                                    ownerEncryptedMemberKey = "owner-key",
                                                ),
                                            ),
                                        )
                                    }.bodyAsText(),
                            ).room.id

                    val inviteToken =
                        json
                            .decodeFromString<CreatedInviteResponse>(
                                client
                                    .post(ApiRoutes.ROOM_INVITES.replace("{roomId}", roomId)) {
                                        header(HttpHeaders.Authorization, "Bearer $ownerToken")
                                        header(ApiHeaders.IDEMPOTENCY_KEY, UUID.randomUUID().toString())
                                        contentType(ContentType.Application.Json)
                                        setBody(json.encodeToString(CreateInviteRequest(maxUses = 5, ttlSeconds = 3600L)))
                                    }.bodyAsText(),
                            ).rawToken

                    client.post(ApiRoutes.INVITE_REDEEM) {
                        header(HttpHeaders.Authorization, "Bearer $memberToken")
                        header(ApiHeaders.IDEMPOTENCY_KEY, UUID.randomUUID().toString())
                        contentType(ContentType.Application.Json)
                        setBody(
                            json.encodeToString(
                                RedeemInviteRequest(
                                    rawToken = inviteToken,
                                    encryptedMemberKey = "member-key",
                                    timelineEventPayload = sampleEnvelope("pg-join"),
                                ),
                            ),
                        )
                    }

                    client.post(ApiRoutes.ROOM_CARDS.replace("{roomId}", roomId)) {
                        header(HttpHeaders.Authorization, "Bearer $ownerToken")
                        header(ApiHeaders.IDEMPOTENCY_KEY, UUID.randomUUID().toString())
                        contentType(ContentType.Application.Json)
                        setBody(json.encodeToString(CreateCardPayloadRequest(sampleEnvelope("pg-c1"))))
                    }
                    val card2 =
                        json
                            .decodeFromString<CardResponse>(
                                client
                                    .post(ApiRoutes.ROOM_CARDS.replace("{roomId}", roomId)) {
                                        header(HttpHeaders.Authorization, "Bearer $memberToken")
                                        header(ApiHeaders.IDEMPOTENCY_KEY, UUID.randomUUID().toString())
                                        contentType(ContentType.Application.Json)
                                        setBody(json.encodeToString(CreateCardPayloadRequest(sampleEnvelope("pg-c2"))))
                                    }.bodyAsText(),
                            ).card

                    client.delete(
                        ApiRoutes.ROOM_CARD_BY_ID.replace("{roomId}", roomId).replace("{cardId}", card2.id) +
                            "?expectedVersion=${card2.version}",
                    ) {
                        header(HttpHeaders.Authorization, "Bearer $ownerToken")
                        header(ApiHeaders.IDEMPOTENCY_KEY, UUID.randomUUID().toString())
                    }

                    client.post(ApiRoutes.ROOM_SETTLEMENTS.replace("{roomId}", roomId)) {
                        header(HttpHeaders.Authorization, "Bearer $ownerToken")
                        header(ApiHeaders.IDEMPOTENCY_KEY, UUID.randomUUID().toString())
                        contentType(ContentType.Application.Json)
                        setBody(
                            json.encodeToString(
                                CreateSettlementRequest(
                                    payerUserId = "pg-member",
                                    payeeUserId = "pg-owner",
                                    encryptedSummary = sampleEnvelope("pg-s1"),
                                ),
                            ),
                        )
                    }
                    client.post(ApiRoutes.ROOM_SETTLEMENTS.replace("{roomId}", roomId)) {
                        header(HttpHeaders.Authorization, "Bearer $memberToken")
                        header(ApiHeaders.IDEMPOTENCY_KEY, UUID.randomUUID().toString())
                        contentType(ContentType.Application.Json)
                        setBody(
                            json.encodeToString(
                                CreateSettlementRequest(
                                    payerUserId = "pg-owner",
                                    payeeUserId = "pg-member",
                                    encryptedSummary = sampleEnvelope("pg-s2"),
                                ),
                            ),
                        )
                    }

                    // 403 anti-IDOR
                    val outsiderRes =
                        client.get(ApiRoutes.ROOM_SNAPSHOT.replace("{roomId}", roomId)) {
                            header(HttpHeaders.Authorization, "Bearer $outsiderToken")
                        }
                    outsiderRes.status shouldBe HttpStatusCode.Forbidden
                    json.decodeFromString<StandardErrorResponse>(outsiderRes.bodyAsText()).code shouldBe
                        StandardErrorCodes.FORBIDDEN

                    // 200 happy path (includeDeleted=false)
                    val snapRes =
                        client.get(ApiRoutes.ROOM_SNAPSHOT.replace("{roomId}", roomId)) {
                            header(HttpHeaders.Authorization, "Bearer $ownerToken")
                        }
                    snapRes.status shouldBe HttpStatusCode.OK
                    val snapshot = json.decodeFromString<GetRoomSnapshotResponse>(snapRes.bodyAsText())
                    snapshot.room.id shouldBe roomId
                    snapshot.members shouldHaveSize 2
                    snapshot.cards shouldHaveSize 1
                    snapshot.settlements shouldHaveSize 2
                    snapshot.snapshotSequence shouldBeGreaterThanOrEqual snapshot.room.currentSequence
                    snapshot.serverTimeEpochMs shouldBeGreaterThan 0L

                    // 200 with includeDeleted=true
                    val snapDelRes =
                        client.get(ApiRoutes.ROOM_SNAPSHOT.replace("{roomId}", roomId) + "?includeDeleted=true") {
                            header(HttpHeaders.Authorization, "Bearer $ownerToken")
                        }
                    snapDelRes.status shouldBe HttpStatusCode.OK
                    json.decodeFromString<GetRoomSnapshotResponse>(snapDelRes.bodyAsText()).cards shouldHaveSize 2

                    // Soft-delete room -> 404
                    client.delete(
                        ApiRoutes.ROOM_BY_ID.replace("{roomId}", roomId) + "?expectedVersion=${snapshot.room.version}",
                    ) {
                        header(HttpHeaders.Authorization, "Bearer $ownerToken")
                        header(ApiHeaders.IDEMPOTENCY_KEY, UUID.randomUUID().toString())
                    }
                    val deletedRes =
                        client.get(ApiRoutes.ROOM_SNAPSHOT.replace("{roomId}", roomId)) {
                            header(HttpHeaders.Authorization, "Bearer $ownerToken")
                        }
                    deletedRes.status shouldBe HttpStatusCode.NotFound
                    json.decodeFromString<StandardErrorResponse>(deletedRes.bodyAsText()).code shouldBe
                        StandardErrorCodes.NOT_FOUND
                }
            }
        }
    })
