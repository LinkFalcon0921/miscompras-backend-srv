package com.miscompras.backend.infrastructure.db.repositories

import com.miscompras.backend.application.services.DefaultCardService
import com.miscompras.backend.application.services.DefaultInviteService
import com.miscompras.backend.application.services.DefaultMemberService
import com.miscompras.backend.application.services.DefaultRoomService
import com.miscompras.backend.application.services.DefaultSettlementService
import com.miscompras.backend.application.services.DefaultTimelineService
import com.miscompras.backend.application.services.DefaultZeroKnowledgeGuard
import com.miscompras.backend.contracts.common.BackendDomainException
import com.miscompras.backend.contracts.common.ClockProvider
import com.miscompras.backend.contracts.common.IdGenerator
import com.miscompras.backend.contracts.config.DatabaseEngineConfig
import com.miscompras.backend.contracts.config.PaginationLimitsConfig
import com.miscompras.backend.contracts.domain.CreateCardCommand
import com.miscompras.backend.contracts.domain.CreateInviteCommand
import com.miscompras.backend.contracts.domain.CreateRoomCommand
import com.miscompras.backend.contracts.domain.CreateSettlementCommand
import com.miscompras.backend.contracts.domain.RedeemInviteCommand
import com.miscompras.backend.contracts.domain.UpdateCardCommand
import com.miscompras.backend.contracts.domain.UpdateRoomCommand
import com.miscompras.backend.contracts.domain.UpdateSettlementCommand
import com.miscompras.backend.infrastructure.db.DefaultFlywayMigrationRunner
import com.miscompras.backend.infrastructure.db.DefaultTursoDatabaseProvider
import com.miscompras.core.contracts.ApiErrorCode
import com.miscompras.core.contracts.SequencePageRequest
import com.miscompras.core.contracts.domain.EnvelopeValidator
import com.miscompras.core.contracts.domain.LifecyclePolicyValidator
import com.miscompras.core.contracts.domain.PolicyDecision
import com.miscompras.core.contracts.flags.ScopedFlagManager
import com.miscompras.core.models.DefaultEncryptionAlgorithms
import com.miscompras.core.models.EncryptedEnvelope
import com.miscompras.core.models.FlagEntry
import com.miscompras.core.models.FlagEnvironment
import com.miscompras.core.models.FlagEvaluationContext
import com.miscompras.core.models.FlagPlatform
import com.miscompras.core.models.FlagSnapshot
import com.miscompras.core.models.FlagValueType
import com.miscompras.core.models.LiveOperationalRole
import com.miscompras.core.models.MemberPaymentStatus
import com.miscompras.core.models.RoomLifecycleMode
import com.miscompras.core.models.RoomPermissionRole
import com.miscompras.core.models.RoomState
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldNotContain
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import java.nio.file.Files
import java.sql.SQLException
import java.time.Instant

class DomainRepositoriesAndServicesSpec :
    DescribeSpec({
        class MutableClock(
            var epochMillis: Long = 1_700_000_000_000L,
        ) : ClockProvider {
            override fun nowEpochMillis(): Long = epochMillis

            override fun nowIsoUtc(): String = Instant.ofEpochMilli(epochMillis).toString()

            fun advanceMillis(ms: Long) {
                epochMillis += ms
            }
        }

        class CounterIdGenerator : IdGenerator {
            private var counter = 0

            override fun nextId(): String = "id-${++counter}"
        }

        fun envelope(tag: String): EncryptedEnvelope =
            EncryptedEnvelope(
                keyVersion = 1,
                algorithm = DefaultEncryptionAlgorithms.AES_256_GCM,
                nonce = "nonce-$tag",
                ciphertext = "ciphertext-$tag",
                byteLength = 64,
                schemaVersion = 1,
                aad = "aad-$tag",
            )

        val permissiveFlags =
            object : ScopedFlagManager {
                override val scope: String = "backend"
                override val context: FlagEvaluationContext =
                    FlagEvaluationContext(platform = FlagPlatform.BACKEND, environment = FlagEnvironment.DEV)

                override fun evaluateEntry(
                    key: String,
                    expectedType: FlagValueType?,
                ): FlagEntry? = null

                override fun isEnabled(
                    key: String,
                    defaultValue: Boolean,
                ): Boolean = defaultValue

                override fun getString(
                    key: String,
                    defaultValue: String,
                ): String = defaultValue

                override fun getLong(
                    key: String,
                    defaultValue: Long,
                ): Long = defaultValue

                override fun getJson(
                    key: String,
                    defaultValue: JsonElement,
                ): JsonElement = JsonNull

                override fun snapshot(): FlagSnapshot =
                    FlagSnapshot(
                        environment = FlagEnvironment.DEV,
                        platform = FlagPlatform.BACKEND,
                        revision = "fake",
                        flags = emptyMap(),
                        source = "fake",
                    )

                override fun childScope(subScope: String): ScopedFlagManager = this
            }

        val permissiveEnvelopeValidator =
            object : EnvelopeValidator {
                override fun validate(envelope: EncryptedEnvelope): PolicyDecision = PolicyDecision.Allowed

                override fun validateMediaBlobSize(byteLength: Long): PolicyDecision = PolicyDecision.Allowed
            }

        describe("DefaultSqlExceptionMapper") {
            it("maps SQLite and PostgreSQL constraint errors to safe AppErrors without leaking SQL or table names") {
                val mapper = DefaultSqlExceptionMapper()
                val pgUnique =
                    mapper.toDomainException(
                        SQLException("duplicate key violates uq_room_invites on table room_invites", "23505"),
                    )
                pgUnique.httpStatus shouldBe 409
                pgUnique.errorCode shouldBe ApiErrorCode.IDEMPOTENCY_CONFLICT
                pgUnique.message shouldNotContain "room_invites"
                pgUnique.message shouldNotContain "uq_room_invites"

                val pgFk = mapper.toDomainException(SQLException("fk_cards_creator_member", "23503"))
                pgFk.httpStatus shouldBe 409
                pgFk.message shouldNotContain "fk_cards_creator_member"

                val pgCheck = mapper.toDomainException(SQLException("chk_cards_byte_size", "23514"))
                pgCheck.httpStatus shouldBe 422
                pgCheck.errorCode shouldBe ApiErrorCode.VALIDATION_ERROR
                pgCheck.message shouldNotContain "chk_cards_byte_size"

                mapper.mapToAppError(null, 2067).httpStatus shouldBe 409
                mapper.mapToAppError(null, 1555).httpStatus shouldBe 409
                mapper.mapToAppError(null, 787).httpStatus shouldBe 409
                mapper.mapToAppError(null, 275).httpStatus shouldBe 422
                mapper.mapToAppError(null, 1299).httpStatus shouldBe 422
                mapper.mapToAppError(null, 19, "UNIQUE constraint failed: room_invites.token_hash").httpStatus shouldBe 409
                mapper.mapToAppError("08006", 0).httpStatus shouldBe 500
            }
        }

        describe("All 6 Exposed repositories and 6 domain services on real SQLite/Turso V2") {
            it("executes full Zero-Knowledge lifecycle across rooms, invites, members, cards, timeline, and settlements") {
                val tempDir = Files.createTempDirectory("miscompras-phase23-test")
                val dbFile = tempDir.resolve("phase23.db").toAbsolutePath().toString()
                val provider =
                    DefaultTursoDatabaseProvider(
                        DatabaseEngineConfig.Turso(primaryUrl = "file:$dbFile", maxPoolSize = 1),
                        ::DefaultFlywayMigrationRunner,
                    )
                provider.init()

                try {
                    val clock = MutableClock()
                    val ids = CounterIdGenerator()
                    val zkGuard = DefaultZeroKnowledgeGuard(permissiveEnvelopeValidator, permissiveFlags)
                    val lifecycleValidator =
                        object : LifecyclePolicyValidator {
                            override fun computeRestoreCooldownUntilEpochMs(deletedAtEpochMs: Long): Long = deletedAtEpochMs + 2_000L

                            override fun canRestore(
                                isDeleted: Boolean,
                                restoreCooldownUntilEpochMs: Long?,
                                nowEpochMs: Long,
                            ): PolicyDecision =
                                when {
                                    !isDeleted -> PolicyDecision.Denied(ApiErrorCode.INVALID_STATE_TRANSITION, "Not deleted")
                                    restoreCooldownUntilEpochMs != null && nowEpochMs < restoreCooldownUntilEpochMs ->
                                        PolicyDecision.Denied(ApiErrorCode.RESTORE_COOLDOWN_ACTIVE, "Cooldown active")
                                    else -> PolicyDecision.Allowed
                                }

                            override fun canMutateRoom(
                                isImmutableRecord: Boolean,
                                isDeleted: Boolean,
                            ): PolicyDecision =
                                when {
                                    isImmutableRecord -> PolicyDecision.Denied(ApiErrorCode.ROOM_IMMUTABLE_RECORD, "Immutable")
                                    isDeleted -> PolicyDecision.Denied(ApiErrorCode.ROOM_DELETED_READ_ONLY, "Deleted")
                                    else -> PolicyDecision.Allowed
                                }
                        }

                    val sqlMapper = DefaultSqlExceptionMapper()
                    val roomRepo = DefaultRoomRepository(sqlMapper)
                    val memberRepo = DefaultMemberRepository(sqlMapper)
                    val inviteRepo = DefaultInviteRepository(sqlMapper)
                    val cardRepo = DefaultCardRepository(sqlMapper)
                    val timelineRepo = DefaultTimelineRepository(sqlMapper)
                    val settlementRepo = DefaultSettlementRepository(sqlMapper)

                    val roomService =
                        DefaultRoomService(provider, roomRepo, memberRepo, timelineRepo, zkGuard, lifecycleValidator, clock, ids)
                    val memberService = DefaultMemberService(provider, memberRepo, clock)
                    val inviteService =
                        DefaultInviteService(provider, inviteRepo, memberRepo, roomRepo, timelineRepo, zkGuard, clock, ids)
                    val cardService =
                        DefaultCardService(provider, cardRepo, roomRepo, memberRepo, timelineRepo, zkGuard, lifecycleValidator, clock, ids)
                    val timelineService = DefaultTimelineService(provider, timelineRepo, memberRepo)
                    val settlementService =
                        DefaultSettlementService(provider, settlementRepo, roomRepo, memberRepo, timelineRepo, zkGuard, clock, ids)

                    // 1. Room creation (atomic: room + OWNER + sequence=1 timeline event)
                    val room =
                        roomService.createRoom(
                            CreateRoomCommand(
                                actorUserId = "owner-1",
                                lifecycleMode = RoomLifecycleMode.PERMANENT,
                                encryptedMetadata = envelope("room-meta-v1"),
                                ownerEncryptedMemberKey = "enc-key-owner-1",
                            ),
                        )
                    room.version shouldBe 1L
                    room.currentSequence shouldBe 1L
                    roomService.listRoomsForUser("owner-1") shouldHaveSize 1
                    timelineService.getLatestSequence(room.id, "owner-1") shouldBe 1L

                    // Anti-IDOR: non-member cannot read room
                    shouldThrow<BackendDomainException> {
                        roomService.getRoom(room.id, "intruder-1")
                    }.errorCode shouldBe ApiErrorCode.FORBIDDEN

                    // Optimistic locking on room update
                    val updatedRoom =
                        roomService.updateRoom(
                            UpdateRoomCommand(
                                roomId = room.id,
                                actorUserId = "owner-1",
                                expectedVersion = 1L,
                                newStatus = RoomState.CHECKOUT,
                                encryptedMetadata = envelope("room-meta-v2"),
                            ),
                        )
                    updatedRoom.version shouldBe 2L
                    updatedRoom.status shouldBe RoomState.CHECKOUT

                    shouldThrow<BackendDomainException> {
                        roomService.updateRoom(
                            UpdateRoomCommand(
                                roomId = room.id,
                                actorUserId = "owner-1",
                                expectedVersion = 1L,
                                newStatus = RoomState.ACTIVE,
                            ),
                        )
                    }.httpStatus shouldBe 409

                    // 2. Invites: rawToken returned once, only SHA-256 tokenHash persisted
                    val createdInvite =
                        inviteService.createInvite(
                            CreateInviteCommand(roomId = room.id, actorUserId = "owner-1", maxUses = 1, ttlSeconds = 3600L),
                        )
                    createdInvite.rawToken.isNotBlank().shouldBeTrue()
                    createdInvite.invite.tokenHash shouldNotBe createdInvite.rawToken
                    createdInvite.invite.tokenHash shouldBe DefaultInviteService.sha256Hex(createdInvite.rawToken)

                    val redeemed =
                        inviteService.redeemInvite(
                            RedeemInviteCommand(
                                rawToken = createdInvite.rawToken,
                                actorUserId = "member-2",
                                encryptedMemberKey = "enc-key-member-2",
                                timelineEventPayload = envelope("member-2-joined"),
                            ),
                        )
                    redeemed.invite.currentUses shouldBe 1
                    redeemed.member.userId shouldBe "member-2"
                    redeemed.member.permissionRole shouldBe RoomPermissionRole.MEMBER

                    // Exhausted invite cannot be reused
                    shouldThrow<BackendDomainException> {
                        inviteService.redeemInvite(
                            RedeemInviteCommand(
                                rawToken = createdInvite.rawToken,
                                actorUserId = "member-3",
                                encryptedMemberKey = "enc-key-member-3",
                                timelineEventPayload = envelope("member-3-joined"),
                            ),
                        )
                    }.errorCode shouldBe ApiErrorCode.INVITE_EXPIRED_OR_REVOKED

                    // 3. Members: list, role update, payment update, and last-OWNER protection
                    memberService.listActiveMembers(room.id, "owner-1") shouldHaveSize 2
                    val promoted =
                        memberService.updateMemberRoles(
                            roomId = room.id,
                            actorUserId = "owner-1",
                            targetUserId = "member-2",
                            operationalRole = LiveOperationalRole.BUYER,
                        )
                    promoted.operationalRole shouldBe LiveOperationalRole.BUYER

                    val paid =
                        memberService.updateMemberPayment(
                            roomId = room.id,
                            actorUserId = "member-2",
                            targetUserId = "member-2",
                            paymentStatus = MemberPaymentStatus.PAID,
                            paymentProofBlobId = "blob-receipt-1",
                        )
                    paid.paymentStatus shouldBe MemberPaymentStatus.PAID
                    paid.paymentProofBlobId shouldBe "blob-receipt-1"

                    // Last OWNER cannot leave/be removed
                    shouldThrow<BackendDomainException> {
                        memberService.removeOrLeaveMember(room.id, "owner-1", "owner-1")
                    }.errorCode shouldBe ApiErrorCode.ACCOUNT_DELETION_REQUIRES_OWNERSHIP_TRANSFER

                    // 4. Cards: CRUD, optimistic locking, soft-delete, CONFLICT_DELETE_WINS, cooldown restore
                    val card =
                        cardService.createCard(
                            CreateCardCommand(
                                roomId = room.id,
                                actorUserId = "member-2",
                                encryptedEnvelope = envelope("card-1-v1"),
                            ),
                        )
                    card.version shouldBe 1L
                    cardService.listCards(room.id, "owner-1") shouldHaveSize 1

                    val updatedCard =
                        cardService.updateCard(
                            UpdateCardCommand(
                                roomId = room.id,
                                cardId = card.id,
                                actorUserId = "owner-1",
                                expectedVersion = 1L,
                                encryptedEnvelope = envelope("card-1-v2"),
                            ),
                        )
                    updatedCard.version shouldBe 2L

                    val deletedCard = cardService.softDeleteCard(room.id, card.id, "owner-1", expectedVersion = 2L)
                    deletedCard.deletedAtEpochMs.shouldNotBeNull()
                    deletedCard.version shouldBe 3L

                    // CONFLICT_DELETE_WINS on update after soft-delete
                    shouldThrow<BackendDomainException> {
                        cardService.updateCard(
                            UpdateCardCommand(
                                roomId = room.id,
                                cardId = card.id,
                                actorUserId = "member-2",
                                expectedVersion = 3L,
                                encryptedEnvelope = envelope("card-1-late-edit"),
                            ),
                        )
                    }.errorCode shouldBe ApiErrorCode.CONFLICT_DELETE_WINS

                    // Cooldown blocks immediate restore
                    shouldThrow<BackendDomainException> {
                        cardService.restoreCard(room.id, card.id, "owner-1", expectedVersion = 3L)
                    }.errorCode shouldBe ApiErrorCode.RESTORE_COOLDOWN_ACTIVE

                    // Advance deterministic clock past cooldown -> restore succeeds
                    clock.advanceMillis(2_500L)
                    val restoredCard = cardService.restoreCard(room.id, card.id, "owner-1", expectedVersion = 3L)
                    restoredCard.deletedAtEpochMs.shouldBeNull()
                    restoredCard.version shouldBe 4L

                    // 5. Settlements: reject payer == payee, create, update, immutability guard
                    shouldThrow<BackendDomainException> {
                        settlementService.createSettlement(
                            CreateSettlementCommand(
                                roomId = room.id,
                                actorUserId = "owner-1",
                                payerUserId = "owner-1",
                                payeeUserId = "owner-1",
                                encryptedSummary = envelope("bad-settlement"),
                            ),
                        )
                    }.errorCode shouldBe ApiErrorCode.SELF_SETTLEMENT_NOT_ALLOWED

                    val settlement =
                        settlementService.createSettlement(
                            CreateSettlementCommand(
                                roomId = room.id,
                                actorUserId = "owner-1",
                                payerUserId = "member-2",
                                payeeUserId = "owner-1",
                                encryptedSummary = envelope("settlement-v1"),
                            ),
                        )
                    settlement.version shouldBe 1L

                    val finalizedSettlement =
                        settlementService.updateSettlement(
                            UpdateSettlementCommand(
                                roomId = room.id,
                                settlementId = settlement.id,
                                actorUserId = "owner-1",
                                expectedVersion = 1L,
                                paymentStatus = MemberPaymentStatus.PAID,
                                markImmutable = true,
                            ),
                        )
                    finalizedSettlement.isImmutable.shouldBeTrue()
                    finalizedSettlement.settledAtEpochMs.shouldNotBeNull()
                    finalizedSettlement.version shouldBe 2L

                    // Immutable settlement cannot be modified
                    shouldThrow<BackendDomainException> {
                        settlementService.updateSettlement(
                            UpdateSettlementCommand(
                                roomId = room.id,
                                settlementId = settlement.id,
                                actorUserId = "owner-1",
                                expectedVersion = 2L,
                                paymentStatus = MemberPaymentStatus.PENDING,
                            ),
                        )
                    }.errorCode shouldBe ApiErrorCode.SETTLEMENT_IMMUTABLE_RECORD

                    // 6. Timeline cursor pagination on ReadOnlyReplica
                    val latestSeq = timelineService.getLatestSequence(room.id, "owner-1")
                    latestSeq shouldBe 9L

                    val page1 =
                        timelineService.listTimeline(
                            roomId = room.id,
                            actorUserId = "owner-1",
                            page = SequencePageRequest(afterSequence = null, limit = 5),
                            limits = PaginationLimitsConfig(defaultPageSize = 5, maxPageSize = 10),
                        )
                    page1.items shouldHaveSize 5
                    page1.nextSequence shouldBe 5L
                    page1.hasMore.shouldBeTrue()

                    val page2 =
                        timelineService.listTimeline(
                            roomId = room.id,
                            actorUserId = "owner-1",
                            page = SequencePageRequest(afterSequence = 5L, limit = 5),
                            limits = PaginationLimitsConfig(defaultPageSize = 5, maxPageSize = 10),
                        )
                    page2.items shouldHaveSize 4
                    page2.nextSequence shouldBe 9L
                    page2.hasMore.shouldBeFalse()

                    // 7. Room soft-delete + cooldown + restore
                    val deletedRoom = roomService.softDeleteRoom(room.id, "owner-1", expectedVersion = 2L)
                    deletedRoom.deletedAtEpochMs.shouldNotBeNull()
                    shouldThrow<BackendDomainException> {
                        roomService.restoreRoom(room.id, "owner-1", expectedVersion = 3L)
                    }.errorCode shouldBe ApiErrorCode.RESTORE_COOLDOWN_ACTIVE
                    clock.advanceMillis(2_500L)
                    val restoredRoom = roomService.restoreRoom(room.id, "owner-1", expectedVersion = 3L)
                    restoredRoom.deletedAtEpochMs.shouldBeNull()
                } finally {
                    provider.close()
                    tempDir.toFile().deleteRecursively()
                }
            }
        }
    })
