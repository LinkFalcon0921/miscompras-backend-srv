package com.miscompras.backend.application.services

import com.miscompras.backend.contracts.config.AppEnvironment
import com.miscompras.backend.contracts.realtime.CardEditLockResult
import com.miscompras.backend.contracts.realtime.RoomBroadcastMessage
import com.miscompras.backend.flags.MutableSimulationClock
import com.miscompras.backend.infrastructure.redis.DefaultCacheKeyBuilder
import com.miscompras.backend.infrastructure.redis.InMemoryRoomEventBroadcaster
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.yield

class CardEditLockServiceSpec :
    DescribeSpec({
        describe("DefaultCardEditLockService") {
            it("acquires lock, rejects concurrent editor with Conflict, and broadcasts SSE lock events") {
                val clock = MutableSimulationClock(1_000_000L)
                val broadcaster = InMemoryRoomEventBroadcaster(DefaultCacheKeyBuilder("mc", AppEnvironment.LOCAL))
                val service = DefaultCardEditLockService(broadcaster, clock)

                val sub = async { broadcaster.subscribe("room-1").take(2).toList() }
                yield()

                val first = service.acquireLock("room-1", "card-1", "user-1", leaseTtlMs = 10_000L)
                first.shouldBeInstanceOf<CardEditLockResult.Acquired>()
                first.lock.holderUserId shouldBe "user-1"

                val conflict = service.acquireLock("room-1", "card-1", "user-2", leaseTtlMs = 10_000L)
                conflict.shouldBeInstanceOf<CardEditLockResult.Conflict>()
                conflict.holderUserId shouldBe "user-1"
                conflict.expiresAtEpochMs shouldBe 1_010_000L

                // Explicit release by non-holder fails; release by holder succeeds and broadcasts unlock
                service.releaseLock("room-1", "card-1", "user-2").shouldBeFalse()
                service.releaseLock("room-1", "card-1", "user-1").shouldBeTrue()
                service.getActiveLock("room-1", "card-1").shouldBeNull()

                val events = sub.await()
                events[0] shouldBe
                    RoomBroadcastMessage.CardEditLockUpdated("room-1", "card-1", "user-1", 1_010_000L)
                events[1] shouldBe
                    RoomBroadcastMessage.CardEditLockUpdated("room-1", "card-1", null, null)
                broadcaster.close()
            }

            it("expires lock after lease TTL and releases all user locks on disconnect") {
                val clock = MutableSimulationClock(2_000_000L)
                val broadcaster = InMemoryRoomEventBroadcaster(DefaultCacheKeyBuilder("mc", AppEnvironment.LOCAL))
                val service = DefaultCardEditLockService(broadcaster, clock)

                service.acquireLock("room-1", "card-a", "user-1", leaseTtlMs = 5_000L)
                service.acquireLock("room-1", "card-b", "user-1", leaseTtlMs = 30_000L)

                // Advance 6s -> card-a expired, user-2 can acquire it; card-b still held by user-1
                clock.advanceSeconds(6L)
                service.getActiveLock("room-1", "card-a").shouldBeNull()
                service
                    .acquireLock("room-1", "card-a", "user-2", leaseTtlMs = 5_000L)
                    .shouldBeInstanceOf<CardEditLockResult.Acquired>()

                // Disconnect cleanup for user-1 releases card-b without touching user-2's card-a
                service.releaseAllForUser("room-1", "user-1") shouldBe 1
                service.getActiveLock("room-1", "card-b").shouldBeNull()
                service.getActiveLock("room-1", "card-a").shouldNotBeNull().holderUserId shouldBe "user-2"
                broadcaster.close()
            }
        }
    })
