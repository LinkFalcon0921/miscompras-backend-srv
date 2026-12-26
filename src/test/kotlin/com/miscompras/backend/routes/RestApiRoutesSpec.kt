package com.miscompras.backend.routes

import com.miscompras.backend.contracts.common.ClockProvider
import com.miscompras.backend.contracts.common.IdGenerator
import com.miscompras.backend.contracts.config.AppConfig
import com.miscompras.backend.contracts.config.AppEnvironment
import com.miscompras.backend.contracts.config.BackendFeatureFlag
import com.miscompras.backend.contracts.config.CorsConfig
import com.miscompras.backend.contracts.config.DatabaseEngineConfig
import com.miscompras.backend.contracts.config.JwtConfig
import com.miscompras.backend.contracts.config.PaginationLimitsConfig
import com.miscompras.backend.contracts.config.RateLimitConfig
import com.miscompras.backend.contracts.config.RedisConfig
import com.miscompras.backend.contracts.domain.IdempotencyStore
import com.miscompras.backend.infrastructure.security.DefaultJwtTokenService
import com.miscompras.backend.module
import com.miscompras.core.contracts.ApiErrorCode
import com.miscompras.core.contracts.ApiHeaders
import com.miscompras.core.contracts.ApiQueryParams
import com.miscompras.core.contracts.ApiRoutes
import com.miscompras.core.contracts.CardResponse
import com.miscompras.core.contracts.CreateCardPayloadRequest
import com.miscompras.core.contracts.CreateInviteRequest
import com.miscompras.core.contracts.CreateRoomRequest
import com.miscompras.core.contracts.CreateSettlementRequest
import com.miscompras.core.contracts.CreatedInviteResponse
import com.miscompras.core.contracts.ListCardsResponse
import com.miscompras.core.contracts.ListInvitesResponse
import com.miscompras.core.contracts.ListRoomMembersResponse
import com.miscompras.core.contracts.ListRoomsResponse
import com.miscompras.core.contracts.ListSettlementsResponse
import com.miscompras.core.contracts.RedeemInviteRequest
import com.miscompras.core.contracts.RedeemedInviteResponse
import com.miscompras.core.contracts.RestoreCardRequest
import com.miscompras.core.contracts.RestoreRoomRequest
import com.miscompras.core.contracts.RoomMemberResponse
import com.miscompras.core.contracts.RoomResponse
import com.miscompras.core.contracts.SequencePageResult
import com.miscompras.core.contracts.SettlementResponse
import com.miscompras.core.contracts.StandardErrorCodes
import com.miscompras.core.contracts.StandardErrorResponse
import com.miscompras.core.contracts.UpdateCardPayloadRequest
import com.miscompras.core.contracts.UpdateMemberPaymentRequest
import com.miscompras.core.contracts.UpdateMemberRolesRequest
import com.miscompras.core.contracts.UpdateRoomRequest
import com.miscompras.core.contracts.UpdateSettlementRequest
import com.miscompras.core.contracts.domain.EnvelopePolicyConfig
import com.miscompras.core.models.DefaultEncryptionAlgorithms
import com.miscompras.core.models.EncryptedEnvelope
import com.miscompras.core.models.LiveOperationalRole
import com.miscompras.core.models.MemberPaymentStatus
import com.miscompras.core.models.RoomLifecycleMode
import com.miscompras.core.models.RoomPermissionRole
import com.miscompras.core.models.TimelineEventDto
import com.miscompras.core.models.createCoreJson
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.request.delete
import io.ktor.client.request.get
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
import org.koin.dsl.module
import org.koin.ktor.ext.get
import java.nio.file.Files
import java.security.MessageDigest
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger

class RestApiRoutesSpec :
    DescribeSpec({
        val json = createCoreJson()
        val jwtSecret = "phase-3-3-rest-api-test-secret-32-bytes+"

        class MutableClock(
            var epochMs: Long = 1_750_000_000_000L,
        ) : ClockProvider {
            override fun nowEpochMillis(): Long = epochMs

            override fun nowIsoUtc(): String = Instant.ofEpochMilli(epochMs).toString()

            fun advanceMs(deltaMs: Long) {
                epochMs += deltaMs
            }
        }

        fun sampleEnvelope(tag: String = "v1") =
            EncryptedEnvelope(
                keyVersion = 1,
                algorithm = DefaultEncryptionAlgorithms.AES_256_GCM,
                nonce = "nonce-$tag",
                ciphertext = "cipher-$tag",
                byteLength = 32,
                schemaVersion = 1,
            )

        fun sha256Hex(input: String): String =
            MessageDigest
                .getInstance("SHA-256")
                .digest(input.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }

        fun buildAppConfig(
            dbPath: String,
            rateLimitConfig: RateLimitConfig =
                RateLimitConfig(
                    defaultRequestsPerMinute = 200,
                    authRequestsPerMinute = 20,
                    mutationsRequestsPerMinute = 200,
                    publicBootstrapRequestsPerMinute = 60,
                ),
        ) = AppConfig(
            environment = AppEnvironment.DEV,
            port = 8080,
            logLevel = "INFO",
            database = DatabaseEngineConfig.Turso(primaryUrl = "jdbc:sqlite:$dbPath"),
            redis = RedisConfig(enabled = false),
            jwt =
                JwtConfig(
                    secret = jwtSecret,
                    issuer = "miscompras-test",
                    audience = "miscompras-api",
                    expirationSeconds = 3_600L,
                ),
            cors = CorsConfig(listOf("http://localhost:3000")),
            rateLimit = rateLimitConfig,
            envelopePolicy = EnvelopePolicyConfig(maxPayloadBytes = 4_096, maxMediaBlobBytes = 1_048_576L),
            pagination = PaginationLimitsConfig(defaultPageSize = 20, maxPageSize = 50, maxOfflineMutationsBatch = 50),
            featureFlags =
                mapOf(
                    BackendFeatureFlag.RATE_LIMITING_ENABLED.wireKey to true,
                ),
        )

        describe("Full REST API (25 endpoints) over SQLite/InMemory") {
            it("executes end-to-end Rooms, Invites, Members, Cards, Timeline, Settlements and never leaks secrets") {
                val tempDir = Files.createTempDirectory("miscompras-rest-e2e")
                val dbFile = tempDir.resolve("rest_e2e.db").toAbsolutePath().toString()
                val clock = MutableClock()
                val idSeq = AtomicInteger(1)
                val idGen =
                    object : IdGenerator {
                        override fun nextId(): String = "id-${idSeq.getAndIncrement()}"
                    }
                val config = buildAppConfig(dbFile)
                val tokenService = DefaultJwtTokenService(config.jwt, clock, idGen)
                val ownerToken = tokenService.generateToken(userId = "owner-1")
                val memberToken = tokenService.generateToken(userId = "member-2")
                val outsiderToken = tokenService.generateToken(userId = "outsider-3")

                try {
                    testApplication {
                        application {
                            module(
                                appConfig = config,
                                overrideModules =
                                    listOf(
                                        module {
                                            single<ClockProvider> { clock }
                                        },
                                    ),
                                initializeInfrastructure = true,
                            )
                        }

                        // 1. POST /v1/rooms -> 201 Created
                        val createRoomReq =
                            CreateRoomRequest(
                                lifecycleMode = RoomLifecycleMode.PERMANENT,
                                encryptedMetadata = sampleEnvelope("room-meta-1"),
                                ownerEncryptedMemberKey = "SECRET_OWNER_MEMBER_KEY_XYZ",
                            )
                        val createRoomRes =
                            client.post(ApiRoutes.ROOMS) {
                                header(HttpHeaders.Authorization, "Bearer $ownerToken")
                                header(ApiHeaders.IDEMPOTENCY_KEY, "idem-room-create-1")
                                contentType(ContentType.Application.Json)
                                setBody(json.encodeToString(createRoomReq))
                            }
                        createRoomRes.status shouldBe HttpStatusCode.Created
                        val roomBody = createRoomRes.bodyAsText()
                        roomBody shouldNotContain "SECRET_OWNER_MEMBER_KEY_XYZ"
                        val createdRoom = json.decodeFromString<RoomResponse>(roomBody).room
                        createdRoom.ownerUserId shouldBe "owner-1"
                        createdRoom.version shouldBe 1L

                        // 2. GET /v1/rooms + GET /v1/rooms/{roomId}
                        val listRoomsRes =
                            client.get(ApiRoutes.ROOMS) {
                                header(HttpHeaders.Authorization, "Bearer $ownerToken")
                            }
                        listRoomsRes.status shouldBe HttpStatusCode.OK
                        json.decodeFromString<ListRoomsResponse>(listRoomsRes.bodyAsText()).items shouldHaveSize 1

                        val getRoomRes =
                            client.get("/v1/rooms/${createdRoom.id}") {
                                header(HttpHeaders.Authorization, "Bearer $ownerToken")
                            }
                        getRoomRes.status shouldBe HttpStatusCode.OK

                        // Anti-IDOR: outsider cannot read room
                        val outsiderRoomRes =
                            client.get("/v1/rooms/${createdRoom.id}") {
                                header(HttpHeaders.Authorization, "Bearer $outsiderToken")
                            }
                        outsiderRoomRes.status shouldBe HttpStatusCode.Forbidden

                        // 3. PATCH /v1/rooms/{roomId}
                        val patchRoomRes =
                            client.patch("/v1/rooms/${createdRoom.id}") {
                                header(HttpHeaders.Authorization, "Bearer $ownerToken")
                                header(ApiHeaders.IDEMPOTENCY_KEY, "idem-room-patch-1")
                                contentType(ContentType.Application.Json)
                                setBody(
                                    json.encodeToString(
                                        UpdateRoomRequest(
                                            expectedVersion = 1L,
                                            encryptedMetadata = sampleEnvelope("room-meta-2"),
                                        ),
                                    ),
                                )
                            }
                        patchRoomRes.status shouldBe HttpStatusCode.OK
                        val patchedRoom = json.decodeFromString<RoomResponse>(patchRoomRes.bodyAsText()).room
                        patchedRoom.version shouldBe 2L

                        // 4. POST /v1/rooms/{roomId}/invites + GET /v1/rooms/{roomId}/invites
                        val createInviteRes =
                            client.post("/v1/rooms/${createdRoom.id}/invites") {
                                header(HttpHeaders.Authorization, "Bearer $ownerToken")
                                header(ApiHeaders.IDEMPOTENCY_KEY, "idem-invite-create-1")
                                contentType(ContentType.Application.Json)
                                setBody(json.encodeToString(CreateInviteRequest(maxUses = 2, ttlSeconds = 3600L)))
                            }
                        createInviteRes.status shouldBe HttpStatusCode.Created
                        val createdInviteBody = createInviteRes.bodyAsText()
                        createdInviteBody shouldNotContain "tokenHash"
                        val createdInvite = json.decodeFromString<CreatedInviteResponse>(createdInviteBody)
                        createdInvite.rawToken.shouldNotBeNull()

                        val listInvitesRes =
                            client.get("/v1/rooms/${createdRoom.id}/invites") {
                                header(HttpHeaders.Authorization, "Bearer $ownerToken")
                            }
                        listInvitesRes.status shouldBe HttpStatusCode.OK
                        val listInvitesBody = listInvitesRes.bodyAsText()
                        listInvitesBody shouldNotContain "tokenHash"
                        listInvitesBody shouldNotContain createdInvite.rawToken
                        json.decodeFromString<ListInvitesResponse>(listInvitesBody).items shouldHaveSize 1

                        // 5. POST /v1/invites/redeem -> member-2 joins
                        val redeemRes =
                            client.post(ApiRoutes.INVITE_REDEEM) {
                                header(HttpHeaders.Authorization, "Bearer $memberToken")
                                header(ApiHeaders.IDEMPOTENCY_KEY, "idem-invite-redeem-1")
                                contentType(ContentType.Application.Json)
                                setBody(
                                    json.encodeToString(
                                        RedeemInviteRequest(
                                            rawToken = createdInvite.rawToken,
                                            encryptedMemberKey = "SECRET_MEMBER2_KEY_ABC",
                                            timelineEventPayload = sampleEnvelope("member-joined"),
                                        ),
                                    ),
                                )
                            }
                        redeemRes.status shouldBe HttpStatusCode.OK
                        val redeemBody = redeemRes.bodyAsText()
                        redeemBody shouldNotContain "SECRET_MEMBER2_KEY_ABC"
                        redeemBody shouldNotContain "tokenHash"
                        val redeemed = json.decodeFromString<RedeemedInviteResponse>(redeemBody)
                        redeemed.member.userId shouldBe "member-2"

                        // 6. DELETE /v1/rooms/{roomId}/invites/{inviteId} -> 204 + replay 204
                        val revokeRes =
                            client.delete("/v1/rooms/${createdRoom.id}/invites/${createdInvite.invite.id}") {
                                header(HttpHeaders.Authorization, "Bearer $ownerToken")
                                header(ApiHeaders.IDEMPOTENCY_KEY, "idem-invite-revoke-1")
                            }
                        revokeRes.status shouldBe HttpStatusCode.NoContent

                        val revokeReplay =
                            client.delete("/v1/rooms/${createdRoom.id}/invites/${createdInvite.invite.id}") {
                                header(HttpHeaders.Authorization, "Bearer $ownerToken")
                                header(ApiHeaders.IDEMPOTENCY_KEY, "idem-invite-revoke-1")
                            }
                        revokeReplay.status shouldBe HttpStatusCode.NoContent
                        revokeReplay.headers[ApiHeaders.IDEMPOTENCY_REPLAYED] shouldBe "true"

                        // 7. Members: GET, PATCH roles, PATCH payment
                        val listMembersRes =
                            client.get("/v1/rooms/${createdRoom.id}/members") {
                                header(HttpHeaders.Authorization, "Bearer $ownerToken")
                            }
                        listMembersRes.status shouldBe HttpStatusCode.OK
                        val membersBody = listMembersRes.bodyAsText()
                        membersBody shouldNotContain "SECRET_OWNER_MEMBER_KEY_XYZ"
                        membersBody shouldNotContain "SECRET_MEMBER2_KEY_ABC"
                        membersBody shouldNotContain "encryptedMemberKey"
                        json.decodeFromString<ListRoomMembersResponse>(membersBody).items shouldHaveSize 2

                        val patchRolesRes =
                            client.patch("/v1/rooms/${createdRoom.id}/members/member-2/roles") {
                                header(HttpHeaders.Authorization, "Bearer $ownerToken")
                                header(ApiHeaders.IDEMPOTENCY_KEY, "idem-member-roles-1")
                                contentType(ContentType.Application.Json)
                                setBody(
                                    json.encodeToString(
                                        UpdateMemberRolesRequest(
                                            permissionRole = RoomPermissionRole.ADMIN,
                                            operationalRole = LiveOperationalRole.BUYER,
                                        ),
                                    ),
                                )
                            }
                        patchRolesRes.status shouldBe HttpStatusCode.OK
                        json.decodeFromString<RoomMemberResponse>(patchRolesRes.bodyAsText()).member.permissionRole shouldBe
                            RoomPermissionRole.ADMIN

                        val patchPaymentRes =
                            client.patch("/v1/rooms/${createdRoom.id}/members/member-2/payment") {
                                header(HttpHeaders.Authorization, "Bearer $ownerToken")
                                header(ApiHeaders.IDEMPOTENCY_KEY, "idem-member-pay-1")
                                contentType(ContentType.Application.Json)
                                setBody(
                                    json.encodeToString(
                                        UpdateMemberPaymentRequest(
                                            paymentStatus = MemberPaymentStatus.PAID,
                                            paymentProofBlobId = "blob-proof-1",
                                        ),
                                    ),
                                )
                            }
                        patchPaymentRes.status shouldBe HttpStatusCode.OK
                        json.decodeFromString<RoomMemberResponse>(patchPaymentRes.bodyAsText()).member.paymentStatus shouldBe
                            MemberPaymentStatus.PAID

                        // 8. Cards: POST, GET list, GET by id, PATCH, DELETE, POST restore
                        val createCardRes =
                            client.post("/v1/rooms/${createdRoom.id}/cards") {
                                header(HttpHeaders.Authorization, "Bearer $ownerToken")
                                header(ApiHeaders.IDEMPOTENCY_KEY, "idem-card-create-1")
                                contentType(ContentType.Application.Json)
                                setBody(json.encodeToString(CreateCardPayloadRequest(sampleEnvelope("card-1"))))
                            }
                        createCardRes.status shouldBe HttpStatusCode.Created
                        val card = json.decodeFromString<CardResponse>(createCardRes.bodyAsText()).card

                        val getCardRes =
                            client.get("/v1/rooms/${createdRoom.id}/cards/${card.id}") {
                                header(HttpHeaders.Authorization, "Bearer $memberToken")
                            }
                        getCardRes.status shouldBe HttpStatusCode.OK

                        val patchCardRes =
                            client.patch("/v1/rooms/${createdRoom.id}/cards/${card.id}") {
                                header(HttpHeaders.Authorization, "Bearer $ownerToken")
                                header(ApiHeaders.IDEMPOTENCY_KEY, "idem-card-patch-1")
                                contentType(ContentType.Application.Json)
                                setBody(
                                    json.encodeToString(
                                        UpdateCardPayloadRequest(
                                            expectedVersion = 1L,
                                            encryptedEnvelope = sampleEnvelope("card-1-v2"),
                                        ),
                                    ),
                                )
                            }
                        patchCardRes.status shouldBe HttpStatusCode.OK
                        val patchedCard = json.decodeFromString<CardResponse>(patchCardRes.bodyAsText()).card
                        patchedCard.version shouldBe 2L

                        val deleteCardRes =
                            client.delete("/v1/rooms/${createdRoom.id}/cards/${card.id}?${ApiQueryParams.EXPECTED_VERSION}=2") {
                                header(HttpHeaders.Authorization, "Bearer $ownerToken")
                                header(ApiHeaders.IDEMPOTENCY_KEY, "idem-card-del-1")
                            }
                        deleteCardRes.status shouldBe HttpStatusCode.OK
                        val deletedCard = json.decodeFromString<CardResponse>(deleteCardRes.bodyAsText()).card
                        deletedCard.deletedAtEpochMs.shouldNotBeNull()

                        // GET cards default excludes deleted; includeDeleted=true returns it
                        val activeCardsRes =
                            client.get("/v1/rooms/${createdRoom.id}/cards") {
                                header(HttpHeaders.Authorization, "Bearer $ownerToken")
                            }
                        json.decodeFromString<ListCardsResponse>(activeCardsRes.bodyAsText()).items shouldHaveSize 0

                        val allCardsRes =
                            client.get("/v1/rooms/${createdRoom.id}/cards?${ApiQueryParams.INCLUDE_DELETED}=true") {
                                header(HttpHeaders.Authorization, "Bearer $ownerToken")
                            }
                        json.decodeFromString<ListCardsResponse>(allCardsRes.bodyAsText()).items shouldHaveSize 1

                        // Advance past restore cooldown and restore card
                        clock.advanceMs(60_000L)
                        val restoreCardRes =
                            client.post("/v1/rooms/${createdRoom.id}/cards/${card.id}/restore") {
                                header(HttpHeaders.Authorization, "Bearer $ownerToken")
                                header(ApiHeaders.IDEMPOTENCY_KEY, "idem-card-restore-1")
                                contentType(ContentType.Application.Json)
                                setBody(json.encodeToString(RestoreCardRequest(expectedVersion = deletedCard.version)))
                            }
                        restoreCardRes.status shouldBe HttpStatusCode.OK

                        // 9. Settlements: POST, GET list (+ paymentStatus filter), GET by id, PATCH
                        val createSettlementRes =
                            client.post("/v1/rooms/${createdRoom.id}/settlements") {
                                header(HttpHeaders.Authorization, "Bearer $ownerToken")
                                header(ApiHeaders.IDEMPOTENCY_KEY, "idem-settle-create-1")
                                contentType(ContentType.Application.Json)
                                setBody(
                                    json.encodeToString(
                                        CreateSettlementRequest(
                                            payerUserId = "member-2",
                                            payeeUserId = "owner-1",
                                            encryptedSummary = sampleEnvelope("settlement-1"),
                                        ),
                                    ),
                                )
                            }
                        createSettlementRes.status shouldBe HttpStatusCode.Created
                        val settlement = json.decodeFromString<SettlementResponse>(createSettlementRes.bodyAsText()).settlement

                        val listSettlementsRes =
                            client.get(
                                "/v1/rooms/${createdRoom.id}/settlements?${ApiQueryParams.PAYMENT_STATUS}=${MemberPaymentStatus.PENDING.name}",
                            ) {
                                header(HttpHeaders.Authorization, "Bearer $ownerToken")
                            }
                        listSettlementsRes.status shouldBe HttpStatusCode.OK
                        json.decodeFromString<ListSettlementsResponse>(listSettlementsRes.bodyAsText()).items shouldHaveSize 1

                        val getSettlementRes =
                            client.get("/v1/rooms/${createdRoom.id}/settlements/${settlement.id}") {
                                header(HttpHeaders.Authorization, "Bearer $memberToken")
                            }
                        getSettlementRes.status shouldBe HttpStatusCode.OK

                        val patchSettlementRes =
                            client.patch("/v1/rooms/${createdRoom.id}/settlements/${settlement.id}") {
                                header(HttpHeaders.Authorization, "Bearer $ownerToken")
                                header(ApiHeaders.IDEMPOTENCY_KEY, "idem-settle-patch-1")
                                contentType(ContentType.Application.Json)
                                setBody(
                                    json.encodeToString(
                                        UpdateSettlementRequest(
                                            expectedVersion = 1L,
                                            paymentStatus = MemberPaymentStatus.PAID,
                                        ),
                                    ),
                                )
                            }
                        patchSettlementRes.status shouldBe HttpStatusCode.OK
                        json.decodeFromString<SettlementResponse>(patchSettlementRes.bodyAsText()).settlement.paymentStatus shouldBe
                            MemberPaymentStatus.PAID

                        // 10. Timeline: GET /v1/rooms/{roomId}/timeline
                        val timelineRes =
                            client.get(
                                "/v1/rooms/${createdRoom.id}/timeline?${ApiQueryParams.AFTER_SEQUENCE}=0&${ApiQueryParams.LIMIT}=10",
                            ) {
                                header(HttpHeaders.Authorization, "Bearer $ownerToken")
                            }
                        timelineRes.status shouldBe HttpStatusCode.OK
                        val timelinePage = json.decodeFromString<SequencePageResult<TimelineEventDto>>(timelineRes.bodyAsText())
                        (timelinePage.items.isNotEmpty()) shouldBe true

                        // 11. DELETE member -> 204 No Content
                        val removeMemberRes =
                            client.delete("/v1/rooms/${createdRoom.id}/members/member-2") {
                                header(HttpHeaders.Authorization, "Bearer $ownerToken")
                                header(ApiHeaders.IDEMPOTENCY_KEY, "idem-member-del-1")
                            }
                        removeMemberRes.status shouldBe HttpStatusCode.NoContent

                        // 12. DELETE room + POST restore room
                        val deleteRoomRes =
                            client.delete("/v1/rooms/${createdRoom.id}?${ApiQueryParams.EXPECTED_VERSION}=${patchedRoom.version}") {
                                header(HttpHeaders.Authorization, "Bearer $ownerToken")
                                header(ApiHeaders.IDEMPOTENCY_KEY, "idem-room-del-1")
                            }
                        deleteRoomRes.status shouldBe HttpStatusCode.OK
                        val deletedRoom = json.decodeFromString<RoomResponse>(deleteRoomRes.bodyAsText()).room
                        deletedRoom.deletedAtEpochMs.shouldNotBeNull()

                        clock.advanceMs(60_000L)
                        val restoreRoomRes =
                            client.post("/v1/rooms/${createdRoom.id}/restore") {
                                header(HttpHeaders.Authorization, "Bearer $ownerToken")
                                header(ApiHeaders.IDEMPOTENCY_KEY, "idem-room-restore-1")
                                contentType(ContentType.Application.Json)
                                setBody(json.encodeToString(RestoreRoomRequest(expectedVersion = deletedRoom.version)))
                            }
                        restoreRoomRes.status shouldBe HttpStatusCode.OK
                    }
                } finally {
                    tempDir.toFile().deleteRecursively()
                }
            }

            it("enforces HTTP idempotency (422, replay header, body/query 409, IN_PROGRESS, 4xx release)") {
                val tempDir = Files.createTempDirectory("miscompras-rest-idem")
                val dbFile = tempDir.resolve("rest_idem.db").toAbsolutePath().toString()
                val clock = MutableClock()
                val idGen =
                    object : IdGenerator {
                        private val seq = AtomicInteger(1)

                        override fun nextId(): String = "id-${seq.getAndIncrement()}"
                    }
                val config = buildAppConfig(dbFile)
                val tokenService = DefaultJwtTokenService(config.jwt, clock, idGen)
                val ownerToken = tokenService.generateToken(userId = "owner-1")

                try {
                    testApplication {
                        lateinit var store: IdempotencyStore
                        application {
                            module(
                                appConfig = config,
                                overrideModules =
                                    listOf(
                                        module {
                                            single<ClockProvider> { clock }
                                        },
                                    ),
                                initializeInfrastructure = true,
                            )
                            store = get()
                        }

                        val body1 =
                            json.encodeToString(
                                CreateRoomRequest(
                                    lifecycleMode = RoomLifecycleMode.PERMANENT,
                                    encryptedMetadata = sampleEnvelope("idem-a"),
                                    ownerEncryptedMemberKey = "key-a",
                                ),
                            )
                        val body2 =
                            json.encodeToString(
                                CreateRoomRequest(
                                    lifecycleMode = RoomLifecycleMode.PERMANENT,
                                    encryptedMetadata = sampleEnvelope("idem-b"),
                                    ownerEncryptedMemberKey = "key-b",
                                ),
                            )

                        // Missing Idempotency-Key -> 422
                        val missingKeyRes =
                            client.post(ApiRoutes.ROOMS) {
                                header(HttpHeaders.Authorization, "Bearer $ownerToken")
                                contentType(ContentType.Application.Json)
                                setBody(body1)
                            }
                        missingKeyRes.status shouldBe HttpStatusCode.UnprocessableEntity
                        json.decodeFromString<StandardErrorResponse>(missingKeyRes.bodyAsText()).code shouldBe
                            StandardErrorCodes.VALIDATION_ERROR

                        // Control chars or >128 chars -> 422
                        val tooLongKeyRes =
                            client.post(ApiRoutes.ROOMS) {
                                header(HttpHeaders.Authorization, "Bearer $ownerToken")
                                header(ApiHeaders.IDEMPOTENCY_KEY, "k".repeat(129))
                                contentType(ContentType.Application.Json)
                                setBody(body1)
                            }
                        tooLongKeyRes.status shouldBe HttpStatusCode.UnprocessableEntity

                        // Malformed JSON -> 400 INVALID_PAYLOAD
                        val malformedRes =
                            client.post(ApiRoutes.ROOMS) {
                                header(HttpHeaders.Authorization, "Bearer $ownerToken")
                                header(ApiHeaders.IDEMPOTENCY_KEY, "idem-malformed")
                                contentType(ContentType.Application.Json)
                                setBody("{not-json")
                            }
                        malformedRes.status shouldBe HttpStatusCode.BadRequest
                        json.decodeFromString<StandardErrorResponse>(malformedRes.bodyAsText()).code shouldBe
                            ApiErrorCode.INVALID_PAYLOAD.name

                        // Exact replay -> 201 + X-Idempotency-Replayed: true
                        val firstRes =
                            client.post(ApiRoutes.ROOMS) {
                                header(HttpHeaders.Authorization, "Bearer $ownerToken")
                                header(ApiHeaders.IDEMPOTENCY_KEY, "idem-replay-1")
                                contentType(ContentType.Application.Json)
                                setBody(body1)
                            }
                        firstRes.status shouldBe HttpStatusCode.Created
                        val firstBody = firstRes.bodyAsText()
                        val createdRoomId = json.decodeFromString<RoomResponse>(firstBody).room.id

                        val replayRes =
                            client.post(ApiRoutes.ROOMS) {
                                header(HttpHeaders.Authorization, "Bearer $ownerToken")
                                header(ApiHeaders.IDEMPOTENCY_KEY, "idem-replay-1")
                                contentType(ContentType.Application.Json)
                                setBody(body1)
                            }
                        replayRes.status shouldBe HttpStatusCode.Created
                        replayRes.headers[ApiHeaders.IDEMPOTENCY_REPLAYED] shouldBe "true"
                        replayRes.bodyAsText() shouldBe firstBody

                        // Different body with same key -> 409 IDEMPOTENCY_CONFLICT
                        val conflictRes =
                            client.post(ApiRoutes.ROOMS) {
                                header(HttpHeaders.Authorization, "Bearer $ownerToken")
                                header(ApiHeaders.IDEMPOTENCY_KEY, "idem-replay-1")
                                contentType(ContentType.Application.Json)
                                setBody(body2)
                            }
                        conflictRes.status shouldBe HttpStatusCode.Conflict
                        json.decodeFromString<StandardErrorResponse>(conflictRes.bodyAsText()).code shouldBe
                            StandardErrorCodes.IDEMPOTENCY_CONFLICT

                        // DELETE with different expectedVersion query param and same key -> 409 IDEMPOTENCY_CONFLICT
                        val del1 =
                            client.delete("/v1/rooms/$createdRoomId?${ApiQueryParams.EXPECTED_VERSION}=1") {
                                header(HttpHeaders.Authorization, "Bearer $ownerToken")
                                header(ApiHeaders.IDEMPOTENCY_KEY, "idem-del-query-hash")
                            }
                        del1.status shouldBe HttpStatusCode.OK

                        val delDifferentVersion =
                            client.delete("/v1/rooms/$createdRoomId?${ApiQueryParams.EXPECTED_VERSION}=2") {
                                header(HttpHeaders.Authorization, "Bearer $ownerToken")
                                header(ApiHeaders.IDEMPOTENCY_KEY, "idem-del-query-hash")
                            }
                        delDifferentVersion.status shouldBe HttpStatusCode.Conflict
                        json.decodeFromString<StandardErrorResponse>(delDifferentVersion.bodyAsText()).code shouldBe
                            StandardErrorCodes.IDEMPOTENCY_CONFLICT

                        // Simulated concurrent IN_PROGRESS -> 409 IDEMPOTENCY_IN_PROGRESS + Retry-After
                        val routeKey = "POST ${ApiRoutes.ROOMS}"
                        store.acquire(
                            idempotencyKey = "idem-in-flight",
                            actorId = "owner-1",
                            routeKey = routeKey,
                            requestHash = sha256Hex("$routeKey\n$body1"),
                            ownerToken = "other-worker",
                            inProgressTtlSeconds = 30L,
                        )
                        val inFlightRes =
                            client.post(ApiRoutes.ROOMS) {
                                header(HttpHeaders.Authorization, "Bearer $ownerToken")
                                header(ApiHeaders.IDEMPOTENCY_KEY, "idem-in-flight")
                                contentType(ContentType.Application.Json)
                                setBody(body1)
                            }
                        inFlightRes.status shouldBe HttpStatusCode.Conflict
                        inFlightRes.headers[ApiHeaders.RETRY_AFTER].shouldNotBeNull()
                        json.decodeFromString<StandardErrorResponse>(inFlightRes.bodyAsText()).code shouldBe
                            ApiErrorCode.IDEMPOTENCY_IN_PROGRESS.name

                        // 4xx error (e.g. optimistic lock 409) releases lock so corrected retry with same key succeeds
                        val roomFor4xx =
                            json
                                .decodeFromString<RoomResponse>(
                                    client
                                        .post(ApiRoutes.ROOMS) {
                                            header(HttpHeaders.Authorization, "Bearer $ownerToken")
                                            header(ApiHeaders.IDEMPOTENCY_KEY, "idem-room-4xx-setup")
                                            contentType(ContentType.Application.Json)
                                            setBody(body1)
                                        }.bodyAsText(),
                                ).room

                        val stalePatch =
                            client.patch("/v1/rooms/${roomFor4xx.id}") {
                                header(HttpHeaders.Authorization, "Bearer $ownerToken")
                                header(ApiHeaders.IDEMPOTENCY_KEY, "idem-retry-after-4xx")
                                contentType(ContentType.Application.Json)
                                setBody(
                                    json.encodeToString(
                                        UpdateRoomRequest(
                                            expectedVersion = 99L,
                                            encryptedMetadata = sampleEnvelope("stale"),
                                        ),
                                    ),
                                )
                            }
                        stalePatch.status shouldBe HttpStatusCode.Conflict

                        val fixedPatch =
                            client.patch("/v1/rooms/${roomFor4xx.id}") {
                                header(HttpHeaders.Authorization, "Bearer $ownerToken")
                                header(ApiHeaders.IDEMPOTENCY_KEY, "idem-retry-after-4xx")
                                contentType(ContentType.Application.Json)
                                setBody(
                                    json.encodeToString(
                                        UpdateRoomRequest(
                                            expectedVersion = 1L,
                                            encryptedMetadata = sampleEnvelope("fixed"),
                                        ),
                                    ),
                                )
                            }
                        fixedPatch.status shouldBe HttpStatusCode.OK
                    }
                } finally {
                    tempDir.toFile().deleteRecursively()
                }
            }

            it("validates query and path edges returning 422 instead of 500") {
                val tempDir = Files.createTempDirectory("miscompras-rest-validation")
                val dbFile = tempDir.resolve("rest_validation.db").toAbsolutePath().toString()
                val clock = MutableClock()
                val idGen =
                    object : IdGenerator {
                        override fun nextId(): String = "id-val-1"
                    }
                val config = buildAppConfig(dbFile)
                val token = DefaultJwtTokenService(config.jwt, clock, idGen).generateToken(userId = "owner-1")

                try {
                    testApplication {
                        application {
                            module(
                                appConfig = config,
                                overrideModules =
                                    listOf(
                                        module {
                                            single<ClockProvider> { clock }
                                        },
                                    ),
                                initializeInfrastructure = true,
                            )
                        }

                        // DELETE room without expectedVersion -> 422
                        client
                            .delete("/v1/rooms/r-1") {
                                header(HttpHeaders.Authorization, "Bearer $token")
                                header(ApiHeaders.IDEMPOTENCY_KEY, "idem-v1")
                            }.status shouldBe HttpStatusCode.UnprocessableEntity

                        // DELETE card with expectedVersion=0 -> 422
                        client
                            .delete("/v1/rooms/r-1/cards/c-1?${ApiQueryParams.EXPECTED_VERSION}=0") {
                                header(HttpHeaders.Authorization, "Bearer $token")
                                header(ApiHeaders.IDEMPOTENCY_KEY, "idem-v2")
                            }.status shouldBe HttpStatusCode.UnprocessableEntity

                        // GET timeline with afterSequence=-1 -> 422
                        client
                            .get("/v1/rooms/r-1/timeline?${ApiQueryParams.AFTER_SEQUENCE}=-1") {
                                header(HttpHeaders.Authorization, "Bearer $token")
                            }.status shouldBe HttpStatusCode.UnprocessableEntity

                        // GET timeline with limit > maxPageSize (50) -> 422
                        client
                            .get("/v1/rooms/r-1/timeline?${ApiQueryParams.LIMIT}=999") {
                                header(HttpHeaders.Authorization, "Bearer $token")
                            }.status shouldBe HttpStatusCode.UnprocessableEntity

                        // GET cards with non-strict includeDeleted -> 422
                        client
                            .get("/v1/rooms/r-1/cards?${ApiQueryParams.INCLUDE_DELETED}=maybe") {
                                header(HttpHeaders.Authorization, "Bearer $token")
                            }.status shouldBe HttpStatusCode.UnprocessableEntity

                        // GET settlements with invalid paymentStatus -> 422
                        client
                            .get("/v1/rooms/r-1/settlements?${ApiQueryParams.PAYMENT_STATUS}=UNKNOWN_STATUS") {
                                header(HttpHeaders.Authorization, "Bearer $token")
                            }.status shouldBe HttpStatusCode.UnprocessableEntity
                    }
                } finally {
                    tempDir.toFile().deleteRecursively()
                }
            }
        }
    })
