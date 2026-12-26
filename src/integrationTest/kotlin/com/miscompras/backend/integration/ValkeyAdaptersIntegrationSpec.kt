package com.miscompras.backend.integration

import com.miscompras.backend.contracts.common.ClockProvider
import com.miscompras.backend.contracts.config.AppEnvironment
import com.miscompras.backend.contracts.config.RedisConfig
import com.miscompras.backend.contracts.domain.IdempotencyAcquireResult
import com.miscompras.backend.contracts.domain.IdempotencyRecord
import com.miscompras.backend.contracts.domain.IdempotencyState
import com.miscompras.backend.contracts.health.HealthStatus
import com.miscompras.backend.contracts.realtime.RoomBroadcastMessage
import com.miscompras.backend.infrastructure.redis.DefaultCacheKeyBuilder
import com.miscompras.backend.infrastructure.redis.DefaultValkeyCacheStore
import com.miscompras.backend.infrastructure.redis.DefaultValkeyClientProvider
import com.miscompras.backend.infrastructure.redis.DefaultValkeyIdempotencyStore
import com.miscompras.backend.infrastructure.redis.DefaultValkeyRateLimitStore
import com.miscompras.backend.infrastructure.redis.DefaultValkeyRoomEventBroadcaster
import com.miscompras.backend.integration.IntegrationContainersSupport.valkeyUri
import com.miscompras.core.contracts.RealtimeEventEnvelope
import com.miscompras.core.models.DefaultEncryptionAlgorithms
import com.miscompras.core.models.EncryptedEnvelope
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import java.time.Instant
import kotlin.time.Duration.Companion.seconds

class ValkeyAdaptersIntegrationSpec :
    DescribeSpec({
        val valkeyContainer = IntegrationContainersSupport.createValkeyContainer()
        lateinit var clientProvider: DefaultValkeyClientProvider
        val keyBuilder = DefaultCacheKeyBuilder(keyPrefix = "mc", environment = AppEnvironment.LOCAL)
        val clock =
            object : ClockProvider {
                override fun nowEpochMillis(): Long = System.currentTimeMillis()

                override fun nowIsoUtc(): String = Instant.now().toString()
            }

        beforeSpec {
            valkeyContainer.start()
            clientProvider =
                DefaultValkeyClientProvider(
                    RedisConfig(
                        enabled = true,
                        uri = valkeyContainer.valkeyUri(),
                    ),
                )
        }

        afterSpec {
            clientProvider.close()
            valkeyContainer.stop()
        }

        describe("Valkey adapters against real valkey/valkey:9.2.2-alpine") {
            it("enforces Lua CAS/CAD ownership semantics in DefaultValkeyIdempotencyStore") {
                val store = DefaultValkeyIdempotencyStore(clientProvider, keyBuilder, clock)

                val acquired =
                    store.acquire(
                        idempotencyKey = "valkey-idem-1",
                        actorId = "user-1",
                        routeKey = "POST /v1/rooms",
                        requestHash = "hash-abc",
                        ownerToken = "owner-1",
                        inProgressTtlSeconds = 30L,
                    )
                acquired.shouldBeInstanceOf<IdempotencyAcquireResult.Acquired>()

                // Same hash while IN_PROGRESS -> InProgress
                val concurrent =
                    store.acquire(
                        idempotencyKey = "valkey-idem-1",
                        actorId = "user-1",
                        routeKey = "POST /v1/rooms",
                        requestHash = "hash-abc",
                        ownerToken = "owner-2",
                        inProgressTtlSeconds = 30L,
                    )
                concurrent.shouldBeInstanceOf<IdempotencyAcquireResult.InProgress>()

                // Different hash -> PayloadConflict
                val conflict =
                    store.acquire(
                        idempotencyKey = "valkey-idem-1",
                        actorId = "user-1",
                        routeKey = "POST /v1/rooms",
                        requestHash = "hash-different",
                        ownerToken = "owner-3",
                        inProgressTtlSeconds = 30L,
                    )
                conflict.shouldBeInstanceOf<IdempotencyAcquireResult.PayloadConflict>()

                // Wrong ownerToken cannot release or complete
                store.release("valkey-idem-1", "user-1", "POST /v1/rooms", "wrong-owner").shouldBeFalse()
                val now = clock.nowEpochMillis()
                val record =
                    IdempotencyRecord(
                        idempotencyKey = "valkey-idem-1",
                        actorId = "user-1",
                        routeKey = "POST /v1/rooms",
                        requestHash = "hash-abc",
                        state = IdempotencyState.COMPLETED,
                        ownerToken = "owner-1",
                        responseStatus = 201,
                        responseBodyJson = """{"room":"ok"}""",
                        createdAtEpochMs = now,
                        expiresAtEpochMs = now + 60_000L,
                    )
                store.complete("valkey-idem-1", "user-1", "POST /v1/rooms", "wrong-owner", record, 60L).shouldBeFalse()

                // Right ownerToken completes cleanly
                store.complete("valkey-idem-1", "user-1", "POST /v1/rooms", "owner-1", record, 60L).shouldBeTrue()

                val completed =
                    store.acquire(
                        idempotencyKey = "valkey-idem-1",
                        actorId = "user-1",
                        routeKey = "POST /v1/rooms",
                        requestHash = "hash-abc",
                        ownerToken = "owner-4",
                        inProgressTtlSeconds = 30L,
                    )
                completed.shouldBeInstanceOf<IdempotencyAcquireResult.Completed>()
                completed.record.responseBodyJson shouldBe """{"room":"ok"}"""

                // Release another key with matching ownerToken
                store.acquire("valkey-idem-rel", "user-1", "POST /v1/rooms", "hash-rel", "owner-rel", 30L)
                store.release("valkey-idem-rel", "user-1", "POST /v1/rooms", "owner-rel").shouldBeTrue()
                store.find("valkey-idem-rel", "user-1", "POST /v1/rooms") shouldBe null
            }

            it("enforces atomic Lua INCR + PEXPIRE windowing in DefaultValkeyRateLimitStore") {
                val rlStore = DefaultValkeyRateLimitStore(clientProvider, keyBuilder)
                rlStore.checkHealth().status shouldBe HealthStatus.Healthy

                val d1 = rlStore.checkAndIncrement("api-mutations", "user:u1", limit = 2, windowSeconds = 30L)
                val d2 = rlStore.checkAndIncrement("api-mutations", "user:u1", limit = 2, windowSeconds = 30L)
                val d3 = rlStore.checkAndIncrement("api-mutations", "user:u1", limit = 2, windowSeconds = 30L)

                d1.allowed.shouldBeTrue()
                d1.currentCount shouldBe 1L
                d2.allowed.shouldBeTrue()
                d2.currentCount shouldBe 2L
                d3.allowed.shouldBeFalse()
                d3.currentCount shouldBe 3L
                (d3.retryAfterSeconds in 1L..30L).shouldBeTrue()
            }

            it("stores, retrieves, and invalidates values in DefaultValkeyCacheStore") {
                val cache = DefaultValkeyCacheStore(clientProvider)
                cache.checkHealth().status shouldBe HealthStatus.Healthy

                cache.set("mc:local:test:k1", "value-1", ttl = 30.seconds)
                cache.get("mc:local:test:k1") shouldBe "value-1"
                cache.delete("mc:local:test:k1")
                cache.get("mc:local:test:k1") shouldBe null
            }

            it("fans out RoomBroadcastMessage over real Valkey Pub/Sub in DefaultValkeyRoomEventBroadcaster") {
                val broadcaster = DefaultValkeyRoomEventBroadcaster(clientProvider, keyBuilder)
                try {
                    val envelope =
                        RealtimeEventEnvelope(
                            eventId = "evt-pub-1",
                            roomId = "room-pubsub-1",
                            sequenceNumber = 7L,
                            action = "CARD_CREATED",
                            encryptedPayload =
                                EncryptedEnvelope(
                                    keyVersion = 1,
                                    algorithm = DefaultEncryptionAlgorithms.AES_256_GCM,
                                    nonce = "n-7",
                                    ciphertext = "c-7",
                                    byteLength = 16,
                                    schemaVersion = 1,
                                ),
                            occurredAtEpochMs = clock.nowEpochMillis(),
                        )

                    val receivedDeferred =
                        async {
                            withTimeout(5_000L) {
                                broadcaster.subscribe("room-pubsub-1").first()
                            }
                        }

                    delay(200L)
                    broadcaster.publish("room-pubsub-1", RoomBroadcastMessage.TimelineEvent(envelope))

                    val received = receivedDeferred.await()
                    received.shouldBeInstanceOf<RoomBroadcastMessage.TimelineEvent>()
                    received.envelope.sequenceNumber shouldBe 7L
                    received.envelope.eventId shouldBe "evt-pub-1"
                } finally {
                    broadcaster.close()
                }
            }
        }
    })
