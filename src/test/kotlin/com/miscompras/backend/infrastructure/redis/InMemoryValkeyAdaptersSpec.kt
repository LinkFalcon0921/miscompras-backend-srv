package com.miscompras.backend.infrastructure.redis

import com.miscompras.backend.contracts.cache.CacheEntryOptions
import com.miscompras.backend.contracts.common.ClockProvider
import com.miscompras.backend.contracts.config.AppEnvironment
import com.miscompras.backend.contracts.realtime.RoomBroadcastMessage
import com.miscompras.core.contracts.RealtimeEventEnvelope
import com.miscompras.core.models.DefaultEncryptionAlgorithms
import com.miscompras.core.models.EncryptedEnvelope
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.yield
import kotlin.time.Duration.Companion.seconds

class InMemoryValkeyAdaptersSpec :
    DescribeSpec({
        class MutableTestClock(
            var epochMs: Long = 10_000L,
        ) : ClockProvider {
            override fun nowEpochMillis(): Long = epochMs

            override fun nowIsoUtc(): String = "2026-12-25T00:00:00Z"
        }

        val keyBuilder = DefaultCacheKeyBuilder(keyPrefix = "mc", environment = AppEnvironment.LOCAL)

        describe("InMemoryCacheStore") {
            it("expires entries deterministically using ClockProvider and honors overwriteExisting=false") {
                val clock = MutableTestClock(epochMs = 1_000L)
                val cache = InMemoryCacheStore(clockProvider = clock, maxEntries = 100)

                cache.set("k1", "v1", ttl = 5.seconds)
                cache.get("k1") shouldBe "v1"

                // overwriteExisting=false must NOT replace active key
                cache.set("k1", "v2-ignored", CacheEntryOptions(ttl = 5.seconds, overwriteExisting = false))
                cache.get("k1") shouldBe "v1"

                clock.epochMs = 5_999L
                cache.get("k1") shouldBe "v1"

                clock.epochMs = 6_000L
                cache.get("k1").shouldBeNull()

                // After expiry, overwriteExisting=false inserts cleanly
                cache.set("k1", "v3-after-expiry", CacheEntryOptions(ttl = 5.seconds, overwriteExisting = false))
                cache.get("k1") shouldBe "v3-after-expiry"
            }
        }

        describe("InMemoryRateLimitStore") {
            it("enforces fixed-window quota and resets deterministically via ClockProvider") {
                val clock = MutableTestClock(epochMs = 1_000L)
                val store = InMemoryRateLimitStore(keyBuilder = keyBuilder, clockProvider = clock)

                store.checkAndIncrement("api-authenticated", "user:1", limit = 2, windowSeconds = 10L).allowed.shouldBeTrue()
                store.checkAndIncrement("api-authenticated", "user:1", limit = 2, windowSeconds = 10L).allowed.shouldBeTrue()

                val blocked = store.checkAndIncrement("api-authenticated", "user:1", limit = 2, windowSeconds = 10L)
                blocked.allowed.shouldBeFalse()
                blocked.currentCount shouldBe 3L
                blocked.retryAfterSeconds shouldBe 10L

                clock.epochMs = 11_000L
                val reset = store.checkAndIncrement("api-authenticated", "user:1", limit = 2, windowSeconds = 10L)
                reset.allowed.shouldBeTrue()
                reset.currentCount shouldBe 1L
            }
        }

        describe("InMemoryRoomEventBroadcaster") {
            it("fans out RoomBroadcastMessage to subscribers of the target room only") {
                val broadcaster = InMemoryRoomEventBroadcaster(keyBuilder = keyBuilder)
                val encrypted =
                    EncryptedEnvelope(
                        keyVersion = 1,
                        algorithm = DefaultEncryptionAlgorithms.AES_256_GCM,
                        nonce = "nonce-1",
                        ciphertext = "cipher-1",
                        byteLength = 32,
                        schemaVersion = 1,
                    )
                val message =
                    RoomBroadcastMessage.TimelineEvent(
                        RealtimeEventEnvelope(
                            eventId = "evt-1",
                            roomId = "room-1",
                            sequenceNumber = 1L,
                            action = "CARD_CREATED",
                            encryptedPayload = encrypted,
                            occurredAtEpochMs = 1_750_000_000_000L,
                        ),
                    )
                val otherMessage =
                    RoomBroadcastMessage.TimelineEvent(
                        message.envelope.copy(eventId = "evt-other", roomId = "room-2"),
                    )

                val sub1 = async { broadcaster.subscribe("room-1").take(1).toList() }
                val sub2 = async { broadcaster.subscribe("room-1").take(1).toList() }
                yield()

                broadcaster.publish("room-2", otherMessage)
                broadcaster.publish("room-1", message)

                sub1.await() shouldBe listOf(message)
                sub2.await() shouldBe listOf(message)
            }
        }
    })
