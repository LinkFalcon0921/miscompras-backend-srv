package com.miscompras.backend.auth

import com.miscompras.backend.application.services.DefaultAnonymousSessionExpirationHandler
import com.miscompras.backend.application.services.DefaultAnonymousSessionSseMonitor
import com.miscompras.backend.application.services.DefaultAnonymousSessionTtlPolicy
import com.miscompras.backend.application.services.DefaultCardEditLockService
import com.miscompras.backend.contracts.common.ClockProvider
import com.miscompras.backend.contracts.domain.MemberRepository
import com.miscompras.backend.contracts.domain.RoomMemberRecord
import com.miscompras.backend.contracts.domain.RoomRecord
import com.miscompras.backend.contracts.domain.RoomRepository
import com.miscompras.backend.contracts.persistence.TransactionIsolation
import com.miscompras.backend.contracts.persistence.TransactionMode
import com.miscompras.backend.contracts.persistence.TransactionRunner
import com.miscompras.backend.contracts.persistence.TransactionScope
import com.miscompras.backend.contracts.realtime.RoomBroadcastMessage
import com.miscompras.backend.contracts.realtime.RoomEventBroadcaster
import com.miscompras.backend.contracts.realtime.SseStreamFrame
import com.miscompras.core.models.DefaultEncryptionAlgorithms
import com.miscompras.core.models.EncryptedEnvelope
import com.miscompras.core.models.LiveOperationalRole
import com.miscompras.core.models.MemberPaymentStatus
import com.miscompras.core.models.MemberStatus
import com.miscompras.core.models.RoomLifecycleMode
import com.miscompras.core.models.RoomPermissionRole
import com.miscompras.core.models.RoomState
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class AnonymousSessionExpirationSpec :
    DescribeSpec({
        fun mutableClock(initialMs: Long): Pair<AtomicLong, ClockProvider> {
            val current = AtomicLong(initialMs)
            val clock =
                object : ClockProvider {
                    override fun nowEpochMillis(): Long = current.get()

                    override fun nowIsoUtc(): String = "2026-12-27T00:00:00Z"
                }
            return current to clock
        }

        describe("DefaultAnonymousSessionSseMonitor") {
            val ttlPolicy = DefaultAnonymousSessionTtlPolicy()

            it("waits until 1h threshold, emits session_expiring_soon once, and triggers onExpired at TTL") {
                val baseNow = 1_700_000_000_000L
                val expiresAt = ttlPolicy.calculateExpiresAtEpochMs(ttlHours = 2, nowEpochMs = baseNow)
                val (now, clock) = mutableClock(baseNow)
                val delays = mutableListOf<Long>()
                val frames = mutableListOf<SseStreamFrame>()
                val expiredCalled = AtomicBoolean(false)

                val monitor =
                    DefaultAnonymousSessionSseMonitor(
                        ttlPolicy = ttlPolicy,
                        clockProvider = clock,
                        warningLeadHours = 1,
                        delayFn = { ms ->
                            delays += ms
                            now.addAndGet(ms)
                        },
                    )

                monitor.monitor(
                    expiresAtEpochMs = expiresAt,
                    emitFrame = { frames += it },
                    onExpired = { expiredCalled.set(true) },
                )

                delays shouldBe listOf(3_600_000L, 3_600_000L)
                frames shouldHaveSize 1
                val warning = frames.single() as SseStreamFrame.SessionExpiringSoon
                warning.payload.expiresAt shouldBe expiresAt
                warning.payload.remainingSeconds shouldBe 3_600L
                expiredCalled.get() shouldBe true
            }

            it("emits session_expiring_soon once immediately on reconnect inside the last hour") {
                val baseNow = 1_700_000_000_000L
                val expiresAt = baseNow + 1_800_000L // 30 min left
                val (now, clock) = mutableClock(baseNow)
                val frames = mutableListOf<SseStreamFrame>()
                val expiredCalled = AtomicBoolean(false)

                val monitor =
                    DefaultAnonymousSessionSseMonitor(
                        ttlPolicy = ttlPolicy,
                        clockProvider = clock,
                        warningLeadHours = 1,
                        delayFn = { ms -> now.addAndGet(ms) },
                    )

                monitor.monitor(
                    expiresAtEpochMs = expiresAt,
                    emitFrame = { frames += it },
                    onExpired = { expiredCalled.set(true) },
                )

                frames shouldHaveSize 1
                val warning = frames.single() as SseStreamFrame.SessionExpiringSoon
                warning.payload.expiresAt shouldBe expiresAt
                warning.payload.remainingSeconds shouldBe 1_800L
                expiredCalled.get() shouldBe true
            }

            it("propagates CancellationException without swallowing it") {
                val baseNow = 1_700_000_000_000L
                val (_, clock) = mutableClock(baseNow)
                val monitor =
                    DefaultAnonymousSessionSseMonitor(
                        ttlPolicy = ttlPolicy,
                        clockProvider = clock,
                        delayFn = { throw CancellationException("cancelled") },
                    )

                shouldThrow<CancellationException> {
                    monitor.monitor(
                        expiresAtEpochMs = baseNow + 7_200_000L,
                        emitFrame = {},
                        onExpired = {},
                    )
                }
            }
        }

        describe("DefaultAnonymousSessionExpirationHandler") {
            val sampleEnvelope =
                EncryptedEnvelope(
                    keyVersion = 1,
                    algorithm = DefaultEncryptionAlgorithms.AES_256_GCM,
                    nonce = "nonce-exp",
                    ciphertext = "cipher-exp",
                    byteLength = 32,
                    schemaVersion = 1,
                )

            fun directTxRunner(): TransactionRunner =
                object : TransactionRunner {
                    override suspend fun <T> execute(
                        mode: TransactionMode,
                        isolation: TransactionIsolation,
                        block: TransactionScope.() -> T,
                    ): T =
                        block(
                            object : TransactionScope {
                                override val mode: TransactionMode = mode
                                override val isolation: TransactionIsolation = isolation
                            },
                        )
                }

            fun member(
                roomId: String,
                userId: String,
                role: RoomPermissionRole,
            ) = RoomMemberRecord(
                roomId = roomId,
                userId = userId,
                permissionRole = role,
                operationalRole = LiveOperationalRole.BUYER,
                paymentStatus = MemberPaymentStatus.PENDING,
                status = MemberStatus.ACTIVE,
                encryptedMemberKey = "enc-key",
                joinedAtEpochMs = 1_000L,
                updatedAtEpochMs = 1_000L,
            )

            it("releases card_edit_lock, leaves shared rooms ACTIVE, and archives solo-creator rooms") {
                val (_, clock) = mutableClock(1_700_000_000_000L)
                val broadcaster = mockk<RoomEventBroadcaster>(relaxed = true)
                coEvery { broadcaster.publish(any(), any()) } returns Unit
                val lockService = DefaultCardEditLockService(broadcaster, clock)
                lockService.acquireLock(roomId = "room-shared", cardId = "card-1", actorUserId = "anon-owner")

                val soloRoom =
                    RoomRecord(
                        id = "room-solo",
                        lifecycleMode = RoomLifecycleMode.PERMANENT,
                        ownerUserId = "anon-owner",
                        status = RoomState.ACTIVE,
                        encryptedMetadata = sampleEnvelope,
                        isImmutable = false,
                        currentSequence = 1L,
                        createdAtEpochMs = 1_000L,
                        updatedAtEpochMs = 1_000L,
                        version = 1L,
                    )
                val sharedRoom = soloRoom.copy(id = "room-shared")

                val roomRepo = mockk<RoomRepository>(relaxed = true)
                val memberRepo = mockk<MemberRepository>()
                every { roomRepo.listByUserId("anon-owner", includeDeleted = false) } returns listOf(soloRoom, sharedRoom)
                every { memberRepo.listActiveMembers("room-solo") } returns
                    listOf(member("room-solo", "anon-owner", RoomPermissionRole.OWNER))
                every { memberRepo.listActiveMembers("room-shared") } returns
                    listOf(
                        member("room-shared", "anon-owner", RoomPermissionRole.OWNER),
                        member("room-shared", "other-user", RoomPermissionRole.MEMBER),
                    )
                every {
                    roomRepo.update(
                        roomId = any(),
                        expectedVersion = any(),
                        status = any(),
                        encryptedMetadata = any(),
                        isImmutable = any(),
                        updatedAtEpochMs = any(),
                    )
                } returns soloRoom.copy(status = RoomState.ARCHIVED, version = 2L)

                val handler =
                    DefaultAnonymousSessionExpirationHandler(
                        transactionRunner = directTxRunner(),
                        roomRepository = roomRepo,
                        memberRepository = memberRepo,
                        cardEditLockService = lockService,
                    )

                handler.handleExpiredSession(userId = "anon-owner", nowEpochMs = 2_000L)

                lockService.getActiveLock("room-shared", "card-1") shouldBe null
                coVerify(exactly = 1) {
                    broadcaster.publish(
                        "room-shared",
                        RoomBroadcastMessage.CardEditLockUpdated(
                            roomId = "room-shared",
                            cardId = "card-1",
                            holderUserId = null,
                            expiresAtEpochMs = null,
                        ),
                    )
                }
                verify(exactly = 1) {
                    roomRepo.update(
                        roomId = "room-solo",
                        expectedVersion = 1L,
                        status = RoomState.ARCHIVED,
                        encryptedMetadata = null,
                        isImmutable = null,
                        updatedAtEpochMs = 2_000L,
                    )
                }
                verify(exactly = 0) {
                    roomRepo.update(
                        roomId = "room-shared",
                        expectedVersion = any(),
                        status = any(),
                        encryptedMetadata = any(),
                        isImmutable = any(),
                        updatedAtEpochMs = any(),
                    )
                }
            }
        }
    })
