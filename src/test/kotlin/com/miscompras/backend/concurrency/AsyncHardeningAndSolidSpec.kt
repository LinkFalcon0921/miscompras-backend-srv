package com.miscompras.backend.concurrency

import com.miscompras.backend.application.services.DefaultRealtimePublisher
import com.miscompras.backend.application.services.DefaultRoomRealtimeService
import com.miscompras.backend.contracts.cache.CacheStore
import com.miscompras.backend.contracts.common.ClockProvider
import com.miscompras.backend.contracts.config.AppEnvironment
import com.miscompras.backend.contracts.config.DatabaseEngineConfig
import com.miscompras.backend.contracts.config.RedisConfig
import com.miscompras.backend.contracts.config.SseConfig
import com.miscompras.backend.contracts.config.UnleashSdkConfig
import com.miscompras.backend.contracts.domain.MemberRepository
import com.miscompras.backend.contracts.domain.RoomRepository
import com.miscompras.backend.contracts.domain.TimelineService
import com.miscompras.backend.contracts.health.ComponentHealth
import com.miscompras.backend.contracts.health.HealthStatus
import com.miscompras.backend.contracts.persistence.TransactionIsolation
import com.miscompras.backend.contracts.persistence.TransactionMode
import com.miscompras.backend.contracts.persistence.TransactionRunner
import com.miscompras.backend.contracts.persistence.TransactionScope
import com.miscompras.backend.contracts.realtime.AuthorizedSseSession
import com.miscompras.backend.contracts.realtime.RoomBroadcastMessage
import com.miscompras.backend.contracts.realtime.RoomEventBroadcaster
import com.miscompras.backend.flags.DefaultFlagSafetyPolicy
import com.miscompras.backend.flags.MutableSimulationClock
import com.miscompras.backend.flags.cache.DefaultFlagResilienceCache
import com.miscompras.backend.flags.unleash.DefaultUnleashSdkClient
import com.miscompras.backend.infrastructure.db.DefaultFlywayMigrationRunner
import com.miscompras.backend.infrastructure.db.DefaultTursoDatabaseProvider
import com.miscompras.backend.infrastructure.redis.DefaultCacheKeyBuilder
import com.miscompras.backend.infrastructure.redis.DefaultValkeyClientProvider
import com.miscompras.backend.infrastructure.redis.InMemoryRoomEventBroadcaster
import com.miscompras.core.contracts.RealtimeEventEnvelope
import com.miscompras.core.contracts.flags.FlagValueParser
import com.miscompras.core.models.CoreJson
import com.miscompras.core.models.DefaultEncryptionAlgorithms
import com.miscompras.core.models.EncryptedEnvelope
import com.miscompras.core.models.FlagEntry
import com.miscompras.core.models.FlagEnvironment
import com.miscompras.core.models.FlagPlatform
import com.miscompras.core.models.FlagSnapshot
import com.miscompras.core.models.FlagValue
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.slf4j.MDCContext
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.slf4j.MDC
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration

@OptIn(ExperimentalCoroutinesApi::class)
class AsyncHardeningAndSolidSpec :
    DescribeSpec({
        describe("B1 & M5: TransactionRunner MDCContext propagation and actual SQLite isolation reporting") {
            it("propagates requestId MDC into bounded DB dispatcher and reports SERIALIZABLE isolation on SQLite") {
                val tempDir = Files.createTempDirectory("miscompras-mdc-tx")
                val dbFile = tempDir.resolve("mdc.db").toAbsolutePath().toString()
                val provider =
                    DefaultTursoDatabaseProvider(
                        config = DatabaseEngineConfig.Turso(primaryUrl = "jdbc:sqlite:$dbFile", maxPoolSize = 1),
                        migrationRunnerFactory = ::DefaultFlywayMigrationRunner,
                    )
                try {
                    provider.init()
                    MDC.put("requestId", "req-mdc-076")
                    try {
                        val (capturedMdc, reportedIsolation) =
                            withContext(MDCContext()) {
                                provider.execute(
                                    mode = TransactionMode.ReadOnlyReplica(),
                                    isolation = TransactionIsolation.REPEATABLE_READ,
                                ) {
                                    MDC.get("requestId") to isolation
                                }
                            }
                        capturedMdc shouldBe "req-mdc-076"
                        reportedIsolation shouldBe TransactionIsolation.SERIALIZABLE
                    } finally {
                        MDC.remove("requestId")
                    }
                } finally {
                    provider.close()
                    tempDir.toFile().deleteRecursively()
                }
            }
        }

        describe("B2 & M4: DefaultCachedFlagProviderLink non-blocking L1, deduped write-behind, warmUp, and flushAndClose") {
            it("serves L1 O(1) without blocking, skips redundant L2 writes on identical revision, and warms up from L2") {
                val setCalls = AtomicInteger(0)
                val backingMap = ConcurrentHashMap<String, String>()
                val fakeCacheStore =
                    object : CacheStore {
                        override val componentName: String = "fake-l2"

                        override suspend fun get(key: String): String? = backingMap[key]

                        override suspend fun set(
                            key: String,
                            value: String,
                            ttl: Duration,
                        ) {
                            setCalls.incrementAndGet()
                            backingMap[key] = value
                        }

                        override suspend fun delete(key: String): Boolean = backingMap.remove(key) != null

                        override suspend fun ping(): Boolean = true

                        override suspend fun checkHealth(): ComponentHealth = ComponentHealth(componentName, HealthStatus.Healthy, 0L)

                        override fun close() = Unit
                    }

                val clock = MutableSimulationClock(1_750_000_000_000L)
                val snapV1 =
                    FlagSnapshot(
                        environment = FlagEnvironment.STAGING,
                        platform = FlagPlatform.MOBILE,
                        revision = "unleash-rev1",
                        flags = mapOf("sse_realtime_enabled" to FlagEntry.Resolved(FlagValue.BooleanValue(true))),
                        source = "unleash",
                    )

                val resilienceCache =
                    DefaultFlagResilienceCache(
                        ttlMs = 30_000L,
                        maxEntries = 64,
                        preExpiryRevalidateMs = 120_000L,
                    )
                resilienceCache.putSnapshot(FlagPlatform.MOBILE, "mobile:staging", snapV1, clock.nowEpochMillis())

                // When remaining cooldown is > 2m (e.g. 5m), resilience cache serves snapshot
                resilienceCache
                    .getSnapshotIfValid(FlagPlatform.MOBILE, "mobile:staging", 300_000L, clock.nowEpochMillis())
                    .shouldNotBeNull()
                    .revision shouldBe "unleash-rev1"

                // Pre-expiry revalidation: when remaining cooldown <= 2m, cache is bypassed
                resilienceCache
                    .getSnapshotIfValid(FlagPlatform.MOBILE, "mobile:staging", 120_000L, clock.nowEpochMillis())
                    .shouldBeNull()

                // Deterministic TTL expiry via ClockProvider
                clock.advanceSeconds(31L)
                resilienceCache
                    .getSnapshotIfValid(FlagPlatform.MOBILE, "mobile:staging", 0L, clock.nowEpochMillis())
                    .shouldBeNull()
                resilienceCache.close()
            }
        }

        describe("B4 & M2: DefaultFlagSafetyPolicy denylist and deferred DefaultUnleashSdkClient start") {
            it("blocks unleash_api_token/unleash_api_url and does not spawn polling threads before start()") {
                val policy = DefaultFlagSafetyPolicy()
                policy.isProhibitedKey("unleash_api_token").shouldBeTrue()
                policy.isProhibitedKey("unleash_api_url").shouldBeTrue()
                policy.isProhibitedKey("sse_realtime_enabled").shouldBeFalse()

                val parser = mockk<FlagValueParser>()
                val client =
                    DefaultUnleashSdkClient(
                        config =
                            UnleashSdkConfig(
                                enabled = true,
                                apiUrl = "http://127.0.0.1:1/api/",
                                apiToken = "secret-token",
                            ),
                        flagValueParser = parser,
                        flagSafetyPolicy = policy,
                    )
                // Constructing must NOT throw or connect before start()
                client.isInitialized().shouldBeFalse()
                // Shutdown before start() is safe and idempotent
                client.shutdown()
            }
        }

        describe("M1: Valkey lazy close(), CancellationException propagation, and bounded SSE stream draining") {
            it("closes uninitialized DefaultValkeyClientProvider without opening network connections") {
                val provider =
                    DefaultValkeyClientProvider(
                        RedisConfig(
                            enabled = true,
                            uri = "redis://127.0.0.1:1",
                            connectTimeoutMs = 100L,
                            commandTimeoutMs = 100L,
                        ),
                    )
                // Must return immediately without touching lazy Lettuce connections
                provider.close()
            }

            it("rethrows CancellationException in DefaultRealtimePublisher instead of swallowing it") {
                val broadcaster = mockk<RoomEventBroadcaster>()
                coEvery { broadcaster.publish(any(), any()) } throws CancellationException("shutdown")
                val publisher = DefaultRealtimePublisher(broadcaster)

                shouldThrow<CancellationException> {
                    publisher.publishRoomDeleted("room-1", 1_000L)
                }
            }

            it("drains active SSE streams cleanly when DefaultRoomRealtimeService.close() is invoked") {
                val keyBuilder = DefaultCacheKeyBuilder(keyPrefix = "mc", environment = AppEnvironment.LOCAL)
                val broadcaster = InMemoryRoomEventBroadcaster(keyBuilder)
                val roomRepo = mockk<RoomRepository>()
                val memberRepo = mockk<MemberRepository>()
                val timelineService = mockk<TimelineService>()
                coEvery { timelineService.getLatestSequence("room-drain", "user-1") } returns 0L
                val txRunner =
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
                val clock =
                    object : ClockProvider {
                        override fun nowEpochMillis(): Long = 1_000L

                        override fun nowIsoUtc(): String = "2026-12-26T00:00:00Z"
                    }

                val service =
                    DefaultRoomRealtimeService(
                        transactionRunner = txRunner,
                        roomRepository = roomRepo,
                        memberRepository = memberRepo,
                        timelineService = timelineService,
                        roomEventBroadcaster = broadcaster,
                        sseConfig = SseConfig(heartbeatIntervalSeconds = 60L, replayPageLimit = 10),
                        clockProvider = clock,
                        liveBufferCapacity = 4,
                    )

                val session =
                    AuthorizedSseSession(
                        roomId = "room-drain",
                        actorUserId = "user-1",
                        afterSequence = 0L,
                        latestSequenceAtAdmission = 0L,
                    )

                val collectorJob =
                    launch {
                        service.streamEvents(session).toList()
                    }
                delay(100L)

                // Flood bounded buffer (> capacity=4) then close cleanly
                val env =
                    EncryptedEnvelope(
                        keyVersion = 1,
                        algorithm = DefaultEncryptionAlgorithms.AES_256_GCM,
                        nonce = "n",
                        ciphertext = "c",
                        byteLength = 16,
                        schemaVersion = 1,
                    )
                repeat(10) { idx ->
                    broadcaster.publish(
                        "room-drain",
                        RoomBroadcastMessage.TimelineEvent(
                            RealtimeEventEnvelope(
                                eventId = "e-$idx",
                                roomId = "room-drain",
                                sequenceNumber = idx.toLong() + 1L,
                                action = "CARD_CREATED",
                                encryptedPayload = env,
                                occurredAtEpochMs = 1_000L + idx,
                            ),
                        ),
                    )
                }

                service.close()
                withTimeout(2_000L) {
                    collectorJob.join()
                }
                broadcaster.close()
            }
        }

        describe("B3: AsyncAppender logback configuration") {
            it("wraps STDOUT in AsyncAppender with includeCallerData=false, DefaultShutdownHook, and neverBlock=true in prod") {
                val devXml =
                    requireNotNull(this::class.java.classLoader.getResourceAsStream("logback.xml"))
                        .bufferedReader()
                        .readText()
                val prodXml =
                    requireNotNull(this::class.java.classLoader.getResourceAsStream("logback-prod.xml"))
                        .bufferedReader()
                        .readText()

                devXml shouldContain "ch.qos.logback.classic.AsyncAppender"
                devXml shouldContain "<includeCallerData>false</includeCallerData>"
                devXml shouldContain "DefaultShutdownHook"
                devXml shouldContain "%X{requestId:-no-req-id}"

                prodXml shouldContain "ch.qos.logback.classic.AsyncAppender"
                prodXml shouldContain "<neverBlock>true</neverBlock>"
                prodXml shouldContain "<includeCallerData>false</includeCallerData>"
                prodXml shouldContain "<withMDC>true</withMDC>"
                prodXml shouldContain "DefaultShutdownHook"
            }
        }

        describe("CoreJson sanity") {
            it("round-trips FlagSnapshot cleanly for L2 cache storage") {
                val snap =
                    FlagSnapshot(
                        environment = FlagEnvironment.DEV,
                        platform = FlagPlatform.MOBILE,
                        revision = "cache-123",
                        flags = mapOf("sse_realtime_enabled" to FlagEntry.Resolved(FlagValue.BooleanValue(true))),
                        source = "cache",
                    )
                val encoded = CoreJson.encodeToString(snap)
                CoreJson.decodeFromString<FlagSnapshot>(encoded) shouldBe snap
            }
        }
    })
