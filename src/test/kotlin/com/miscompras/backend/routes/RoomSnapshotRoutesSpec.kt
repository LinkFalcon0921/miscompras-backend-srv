package com.miscompras.backend.routes

import com.miscompras.backend.application.services.DefaultRoomSnapshotService
import com.miscompras.backend.contracts.common.ClockProvider
import com.miscompras.backend.contracts.config.AppConfig
import com.miscompras.backend.contracts.config.AppEnvironment
import com.miscompras.backend.contracts.config.CorsConfig
import com.miscompras.backend.contracts.config.DatabaseEngineConfig
import com.miscompras.backend.contracts.config.FeatureFlagKeys
import com.miscompras.backend.contracts.config.JwtConfig
import com.miscompras.backend.contracts.config.RateLimitConfig
import com.miscompras.backend.contracts.config.RedisConfig
import com.miscompras.backend.contracts.domain.CardRecord
import com.miscompras.backend.contracts.domain.CardRepository
import com.miscompras.backend.contracts.domain.MemberRepository
import com.miscompras.backend.contracts.domain.RoomMemberRecord
import com.miscompras.backend.contracts.domain.RoomRecord
import com.miscompras.backend.contracts.domain.RoomRepository
import com.miscompras.backend.contracts.domain.SettlementRecord
import com.miscompras.backend.contracts.domain.SettlementRepository
import com.miscompras.backend.contracts.persistence.TransactionIsolation
import com.miscompras.backend.contracts.persistence.TransactionMode
import com.miscompras.backend.contracts.persistence.TransactionRunner
import com.miscompras.backend.contracts.persistence.TransactionScope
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
import com.miscompras.core.contracts.ErrorCategory
import com.miscompras.core.contracts.GetRoomSnapshotResponse
import com.miscompras.core.contracts.RedeemInviteRequest
import com.miscompras.core.contracts.RoomResponse
import com.miscompras.core.contracts.StandardErrorCodes
import com.miscompras.core.contracts.StandardErrorResponse
import com.miscompras.core.models.DefaultEncryptionAlgorithms
import com.miscompras.core.models.EncryptedEnvelope
import com.miscompras.core.models.LiveOperationalRole
import com.miscompras.core.models.MemberPaymentStatus
import com.miscompras.core.models.MemberStatus
import com.miscompras.core.models.RoomLifecycleMode
import com.miscompras.core.models.RoomPermissionRole
import com.miscompras.core.models.RoomState
import com.miscompras.core.models.createCoreJson
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.longs.shouldBeGreaterThan
import io.kotest.matchers.longs.shouldBeGreaterThanOrEqual
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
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
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.nio.file.Files
import java.util.UUID

class RoomSnapshotRoutesSpec :
    DescribeSpec({
        val json = createCoreJson()
        val jwtSecret = "room-snapshot-test-secret-key-32-bytes!!"

        fun sampleEnvelope(tag: String) =
            EncryptedEnvelope(
                keyVersion = 1,
                algorithm = DefaultEncryptionAlgorithms.AES_256_GCM,
                nonce = "nonce-$tag",
                ciphertext = "cipher-$tag",
                byteLength = 32,
                schemaVersion = 1,
            )

        fun issueToken(userId: String): String {
            val tokenService =
                DefaultJwtTokenService(
                    config = JwtConfig(secret = jwtSecret, issuer = "issuer", audience = "audience"),
                    clockProvider = DefaultClockProvider(),
                    idGenerator = DefaultIdGenerator(),
                )
            return tokenService.generateToken(userId = userId)
        }

        describe("DefaultRoomSnapshotService single-transaction consistency") {
            it("executes strictly one ReadOnlyReplica REPEATABLE_READ transaction across all 4 repositories") {
                val capturedModes = mutableListOf<Pair<TransactionMode, TransactionIsolation>>()
                val txRunner =
                    object : TransactionRunner {
                        override suspend fun <T> execute(
                            mode: TransactionMode,
                            isolation: TransactionIsolation,
                            block: TransactionScope.() -> T,
                        ): T {
                            capturedModes += mode to isolation
                            val scope =
                                object : TransactionScope {
                                    override val mode: TransactionMode = mode
                                    override val isolation: TransactionIsolation = isolation
                                }
                            return scope.block()
                        }
                    }

                val roomRepo = mockk<RoomRepository>()
                val memberRepo = mockk<MemberRepository>()
                val cardRepo = mockk<CardRepository>()
                val settlementRepo = mockk<SettlementRepository>()
                val clock = mockk<ClockProvider>()

                val room =
                    RoomRecord(
                        id = "room-1",
                        lifecycleMode = RoomLifecycleMode.PERMANENT,
                        ownerUserId = "owner-1",
                        status = RoomState.ACTIVE,
                        encryptedMetadata = sampleEnvelope("meta"),
                        isImmutable = false,
                        currentSequence = 7L,
                        createdAtEpochMs = 1_000L,
                        updatedAtEpochMs = 2_000L,
                        version = 2L,
                    )
                val member =
                    RoomMemberRecord(
                        roomId = "room-1",
                        userId = "owner-1",
                        permissionRole = RoomPermissionRole.OWNER,
                        operationalRole = LiveOperationalRole.BUYER,
                        paymentStatus = MemberPaymentStatus.PENDING,
                        status = MemberStatus.ACTIVE,
                        encryptedMemberKey = "secret-member-key",
                        joinedAtEpochMs = 1_000L,
                        updatedAtEpochMs = 1_000L,
                    )
                val card =
                    CardRecord(
                        id = "card-1",
                        roomId = "room-1",
                        createdByUserId = "owner-1",
                        encryptedEnvelope = sampleEnvelope("card-1"),
                        envelopeByteSize = 32,
                        schemaVersion = 1,
                        createdAtEpochMs = 1_500L,
                        updatedAtEpochMs = 1_500L,
                        version = 1L,
                    )
                val settlement =
                    SettlementRecord(
                        id = "settle-1",
                        roomId = "room-1",
                        payerUserId = "member-2",
                        payeeUserId = "owner-1",
                        paymentStatus = MemberPaymentStatus.PENDING,
                        encryptedSummary = sampleEnvelope("settle-1"),
                        createdAtEpochMs = 1_800L,
                        updatedAtEpochMs = 1_800L,
                        version = 1L,
                    )

                every { roomRepo.findById("room-1", includeDeleted = false) } returns room
                every { memberRepo.findMember("room-1", "owner-1") } returns member
                every { memberRepo.listActiveMembers("room-1") } returns listOf(member)
                every { cardRepo.listByRoom("room-1", includeDeleted = false) } returns listOf(card)
                every { settlementRepo.listByRoom("room-1", paymentStatus = null) } returns listOf(settlement)
                every { clock.nowEpochMillis() } returns 9_999L

                val service =
                    DefaultRoomSnapshotService(
                        transactionRunner = txRunner,
                        roomRepository = roomRepo,
                        memberRepository = memberRepo,
                        cardRepository = cardRepo,
                        settlementRepository = settlementRepo,
                        clockProvider = clock,
                    )

                val result = service.getSnapshot(roomId = "room-1", actorUserId = "owner-1", includeDeleted = false)

                capturedModes shouldHaveSize 1
                capturedModes.single() shouldBe (TransactionMode.ReadOnlyReplica() to TransactionIsolation.REPEATABLE_READ)
                result.room shouldBe room
                result.members shouldHaveSize 1
                result.cards shouldHaveSize 1
                result.settlements shouldHaveSize 1
                result.snapshotSequence shouldBe 7L
                result.serverTimeEpochMs shouldBe 9_999L

                verify(exactly = 1) { memberRepo.findMember("room-1", "owner-1") }
            }
        }

        describe("GET /v1/rooms/{roomId}/snapshot HTTP integration on SQLite") {
            it("serves consistent snapshot with includeDeleted toggle, anti-IDOR 403, 404, and 401") {
                val tempDir = Files.createTempDirectory("miscompras-room-snapshot-sqlite")
                val dbFile = tempDir.resolve("snapshot.db").toAbsolutePath().toString()
                val config =
                    AppConfig(
                        environment = AppEnvironment.DEV,
                        port = 8080,
                        logLevel = "INFO",
                        database = DatabaseEngineConfig.Turso(primaryUrl = "jdbc:sqlite:$dbFile"),
                        redis = RedisConfig(enabled = false),
                        jwt = JwtConfig(secret = jwtSecret, issuer = "issuer", audience = "audience"),
                        cors = CorsConfig(listOf("http://localhost:3000")),
                        rateLimit = RateLimitConfig(defaultRequestsPerMinute = 200),
                        featureFlags =
                            mapOf(
                                FeatureFlagKeys.RATE_LIMIT_ENABLED.propertyKey.lowercase() to false,
                                FeatureFlagKeys.CACHE_ENABLED.propertyKey.lowercase() to false,
                            ),
                    )

                val ownerToken = issueToken("owner-user")
                val memberToken = issueToken("member-user")
                val outsiderToken = issueToken("outsider-user")

                try {
                    testApplication {
                        application {
                            module(appConfig = config, initializeInfrastructure = true)
                        }

                        // 1. Unauthenticated -> 401 UNAUTHORIZED StandardErrorResponse
                        val unauthRes = client.get(ApiRoutes.ROOM_SNAPSHOT.replace("{roomId}", "any-room"))
                        unauthRes.status shouldBe HttpStatusCode.Unauthorized
                        val unauthErr = json.decodeFromString<StandardErrorResponse>(unauthRes.bodyAsText())
                        unauthErr.code shouldBe StandardErrorCodes.UNAUTHORIZED
                        unauthErr.category shouldBe ErrorCategory.AUTH

                        // 2. Non-existent room -> 403 FORBIDDEN (membership-first anti-IDOR parity with getRoom, closing roomId oracle)
                        val missingRes =
                            client.get(ApiRoutes.ROOM_SNAPSHOT.replace("{roomId}", "non-existent-room")) {
                                header(HttpHeaders.Authorization, "Bearer $ownerToken")
                            }
                        missingRes.status shouldBe HttpStatusCode.Forbidden
                        val missingErr = json.decodeFromString<StandardErrorResponse>(missingRes.bodyAsText())
                        missingErr.code shouldBe StandardErrorCodes.FORBIDDEN
                        missingErr.category shouldBe ErrorCategory.AUTH

                        // 3. Create room, invite & redeem member-user, add 2 cards (delete 1), add 2 settlements
                        val createRoomRes =
                            client.post(ApiRoutes.ROOMS) {
                                header(HttpHeaders.Authorization, "Bearer $ownerToken")
                                header(ApiHeaders.IDEMPOTENCY_KEY, UUID.randomUUID().toString())
                                contentType(ContentType.Application.Json)
                                setBody(
                                    json.encodeToString(
                                        CreateRoomRequest(
                                            lifecycleMode = RoomLifecycleMode.PERMANENT,
                                            encryptedMetadata = sampleEnvelope("room-meta"),
                                            ownerEncryptedMemberKey = "owner-secret-key-never-exposed",
                                        ),
                                    ),
                                )
                            }
                        createRoomRes.status shouldBe HttpStatusCode.Created
                        val roomId = json.decodeFromString<RoomResponse>(createRoomRes.bodyAsText()).room.id

                        val createInviteRes =
                            client.post(ApiRoutes.ROOM_INVITES.replace("{roomId}", roomId)) {
                                header(HttpHeaders.Authorization, "Bearer $ownerToken")
                                header(ApiHeaders.IDEMPOTENCY_KEY, UUID.randomUUID().toString())
                                contentType(ContentType.Application.Json)
                                setBody(json.encodeToString(CreateInviteRequest(maxUses = 5, ttlSeconds = 3600L)))
                            }
                        createInviteRes.status shouldBe HttpStatusCode.Created
                        val inviteToken = json.decodeFromString<CreatedInviteResponse>(createInviteRes.bodyAsText()).rawToken

                        val redeemRes =
                            client.post(ApiRoutes.INVITE_REDEEM) {
                                header(HttpHeaders.Authorization, "Bearer $memberToken")
                                header(ApiHeaders.IDEMPOTENCY_KEY, UUID.randomUUID().toString())
                                contentType(ContentType.Application.Json)
                                setBody(
                                    json.encodeToString(
                                        RedeemInviteRequest(
                                            rawToken = inviteToken,
                                            encryptedMemberKey = "member-secret-key-never-exposed",
                                            timelineEventPayload = sampleEnvelope("join"),
                                        ),
                                    ),
                                )
                            }
                        redeemRes.status shouldBe HttpStatusCode.OK

                        val card1Res =
                            client.post(ApiRoutes.ROOM_CARDS.replace("{roomId}", roomId)) {
                                header(HttpHeaders.Authorization, "Bearer $ownerToken")
                                header(ApiHeaders.IDEMPOTENCY_KEY, UUID.randomUUID().toString())
                                contentType(ContentType.Application.Json)
                                setBody(json.encodeToString(CreateCardPayloadRequest(sampleEnvelope("card-active"))))
                            }
                        card1Res.status shouldBe HttpStatusCode.Created

                        val card2Res =
                            client.post(ApiRoutes.ROOM_CARDS.replace("{roomId}", roomId)) {
                                header(HttpHeaders.Authorization, "Bearer $memberToken")
                                header(ApiHeaders.IDEMPOTENCY_KEY, UUID.randomUUID().toString())
                                contentType(ContentType.Application.Json)
                                setBody(json.encodeToString(CreateCardPayloadRequest(sampleEnvelope("card-deleted"))))
                            }
                        card2Res.status shouldBe HttpStatusCode.Created
                        val card2 = json.decodeFromString<CardResponse>(card2Res.bodyAsText()).card

                        val deleteCard2Res =
                            client.delete(
                                ApiRoutes.ROOM_CARD_BY_ID
                                    .replace("{roomId}", roomId)
                                    .replace("{cardId}", card2.id) + "?expectedVersion=${card2.version}",
                            ) {
                                header(HttpHeaders.Authorization, "Bearer $ownerToken")
                                header(ApiHeaders.IDEMPOTENCY_KEY, UUID.randomUUID().toString())
                            }
                        deleteCard2Res.status shouldBe HttpStatusCode.OK

                        val settle1Res =
                            client.post(ApiRoutes.ROOM_SETTLEMENTS.replace("{roomId}", roomId)) {
                                header(HttpHeaders.Authorization, "Bearer $ownerToken")
                                header(ApiHeaders.IDEMPOTENCY_KEY, UUID.randomUUID().toString())
                                contentType(ContentType.Application.Json)
                                setBody(
                                    json.encodeToString(
                                        CreateSettlementRequest(
                                            payerUserId = "member-user",
                                            payeeUserId = "owner-user",
                                            encryptedSummary = sampleEnvelope("settle-1"),
                                        ),
                                    ),
                                )
                            }
                        settle1Res.status shouldBe HttpStatusCode.Created

                        val settle2Res =
                            client.post(ApiRoutes.ROOM_SETTLEMENTS.replace("{roomId}", roomId)) {
                                header(HttpHeaders.Authorization, "Bearer $memberToken")
                                header(ApiHeaders.IDEMPOTENCY_KEY, UUID.randomUUID().toString())
                                contentType(ContentType.Application.Json)
                                setBody(
                                    json.encodeToString(
                                        CreateSettlementRequest(
                                            payerUserId = "owner-user",
                                            payeeUserId = "member-user",
                                            encryptedSummary = sampleEnvelope("settle-2"),
                                        ),
                                    ),
                                )
                            }
                        settle2Res.status shouldBe HttpStatusCode.Created

                        // 4. Anti-IDOR: authenticated non-member -> 403 FORBIDDEN StandardErrorResponse
                        val outsiderRes =
                            client.get(ApiRoutes.ROOM_SNAPSHOT.replace("{roomId}", roomId)) {
                                header(HttpHeaders.Authorization, "Bearer $outsiderToken")
                            }
                        outsiderRes.status shouldBe HttpStatusCode.Forbidden
                        val outsiderErr = json.decodeFromString<StandardErrorResponse>(outsiderRes.bodyAsText())
                        outsiderErr.code shouldBe StandardErrorCodes.FORBIDDEN
                        outsiderErr.category shouldBe ErrorCategory.AUTH

                        // 5. Happy path (default includeDeleted=false)
                        val snapRes =
                            client.get(ApiRoutes.ROOM_SNAPSHOT.replace("{roomId}", roomId)) {
                                header(HttpHeaders.Authorization, "Bearer $memberToken")
                            }
                        snapRes.status shouldBe HttpStatusCode.OK
                        val snapBody = snapRes.bodyAsText()
                        snapBody shouldNotContain "owner-secret-key-never-exposed"
                        snapBody shouldNotContain "member-secret-key-never-exposed"

                        val snapshot = json.decodeFromString<GetRoomSnapshotResponse>(snapBody)
                        snapshot.room.id shouldBe roomId
                        snapshot.members shouldHaveSize 2
                        snapshot.cards shouldHaveSize 1
                        snapshot.settlements shouldHaveSize 2
                        snapshot.snapshotSequence shouldBeGreaterThanOrEqual snapshot.room.currentSequence
                        snapshot.serverTimeEpochMs shouldBeGreaterThan 0L

                        // 6. ?includeDeleted=true returns both active and soft-deleted cards
                        val snapDeletedRes =
                            client.get(ApiRoutes.ROOM_SNAPSHOT.replace("{roomId}", roomId) + "?includeDeleted=true") {
                                header(HttpHeaders.Authorization, "Bearer $ownerToken")
                            }
                        snapDeletedRes.status shouldBe HttpStatusCode.OK
                        val snapshotWithDeleted =
                            json.decodeFromString<GetRoomSnapshotResponse>(snapDeletedRes.bodyAsText())
                        snapshotWithDeleted.cards shouldHaveSize 2

                        // 7. Soft-deleted room -> 404 NOT_FOUND even for owner
                        val deleteRoomRes =
                            client.delete(
                                ApiRoutes.ROOM_BY_ID.replace("{roomId}", roomId) +
                                    "?expectedVersion=${snapshot.room.version}",
                            ) {
                                header(HttpHeaders.Authorization, "Bearer $ownerToken")
                                header(ApiHeaders.IDEMPOTENCY_KEY, UUID.randomUUID().toString())
                            }
                        deleteRoomRes.status shouldBe HttpStatusCode.OK

                        val deletedSnapRes =
                            client.get(ApiRoutes.ROOM_SNAPSHOT.replace("{roomId}", roomId)) {
                                header(HttpHeaders.Authorization, "Bearer $ownerToken")
                            }
                        deletedSnapRes.status shouldBe HttpStatusCode.NotFound
                        val deletedErr = json.decodeFromString<StandardErrorResponse>(deletedSnapRes.bodyAsText())
                        deletedErr.code shouldBe StandardErrorCodes.NOT_FOUND
                        deletedErr.category shouldBe ErrorCategory.NOT_FOUND
                    }
                } finally {
                    tempDir.toFile().deleteRecursively()
                }
            }
        }
    })
