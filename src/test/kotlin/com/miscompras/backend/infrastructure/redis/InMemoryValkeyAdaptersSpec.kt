package com.miscompras.backend.infrastructure.redis

import com.miscompras.backend.application.services.CacheKeyBuilder
import com.miscompras.backend.contracts.common.ClockProvider
import com.miscompras.backend.contracts.config.AppEnvironment
import com.miscompras.core.contracts.RoomEvent
import com.miscompras.core.contracts.RoomEventEnvelope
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

        val keyBuilder = CacheKeyBuilder(keyPrefix = "mc", environment = AppEnvironment.LOCAL)

        describe("InMemoryCacheStore") {
            it("expires entries deterministically using ClockProvider") {
                val clock = MutableTestClock(epochMs = 1_000L)
                val cache = InMemoryCacheStore(clockProvider = clock, maxEntries = 100)

                cache.set("k1", "v1", ttl = 5.seconds)
                cache.get("k1") shouldBe "v1"

                clock.epochMs = 5_999L
                cache.get("k1") shouldBe "v1"

                clock.epochMs = 6_000L
                cache.get("k1").shouldBeNull()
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
            it("fans out RoomEventEnvelope to subscribers of the target room only") {
                val broadcaster = InMemoryRoomEventBroadcaster(keyBuilder = keyBuilder)
                val envelope =
                    RoomEventEnvelope(
                        eventId = "evt-1",
                        sequenceNumber = 1L,
                        roomId = "room-1",
                        timestampUtc = "2026-12-25T00:00:00Z",
                        event = RoomEvent.Heartbeat(serverTimeUtc = "2026-12-25T00:00:00Z"),
                    )
                val otherEnvelope = envelope.copy(eventId = "evt-other", roomId = "room-2")

                val sub1 = async { broadcaster.subscribe("room-1").take(1).toList() }
                val sub2 = async { broadcaster.subscribe("room-1").take(1).toList() }
                yield()

                broadcaster.publish("room-2", otherEnvelope)
                broadcaster.publish("room-1", envelope)

                sub1.await() shouldBe listOf(envelope)
                sub2.await() shouldBe listOf(envelope)
            }
        }
    })
