package com.miscompras.backend.application.services

import com.miscompras.backend.contracts.common.ClockProvider
import com.miscompras.backend.contracts.realtime.CardEditLockResult
import com.miscompras.backend.contracts.realtime.CardEditLockService
import com.miscompras.backend.contracts.realtime.CardEditLockState
import com.miscompras.backend.contracts.realtime.RoomBroadcastMessage
import com.miscompras.backend.contracts.realtime.RoomEventBroadcaster
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap

/**
 * Lock-free in-memory [CardEditLockService] backed by [ConcurrentHashMap] and [ClockProvider]
 * TTL leases, broadcasting `CardEditLockUpdated` events over [RoomEventBroadcaster] without
 * `runBlocking` or database writes.
 */
class DefaultCardEditLockService(
    private val roomEventBroadcaster: RoomEventBroadcaster,
    private val clockProvider: ClockProvider,
) : CardEditLockService {
    private val logger = LoggerFactory.getLogger(DefaultCardEditLockService::class.java)
    private val locks = ConcurrentHashMap<LockKey, CardEditLockState>()

    private data class LockKey(
        val roomId: String,
        val cardId: String,
    )

    override suspend fun acquireLock(
        roomId: String,
        cardId: String,
        actorUserId: String,
        leaseTtlMs: Long,
    ): CardEditLockResult {
        require(roomId.isNotBlank()) { "roomId must not be blank." }
        require(cardId.isNotBlank()) { "cardId must not be blank." }
        require(actorUserId.isNotBlank()) { "actorUserId must not be blank." }
        require(leaseTtlMs > 0L) { "leaseTtlMs must be > 0, got $leaseTtlMs." }

        val key = LockKey(roomId, cardId)
        val now = clockProvider.nowEpochMillis()
        var result: CardEditLockResult? = null
        var changed = false

        locks.compute(key) { _, existing ->
            val active = existing?.takeIf { it.expiresAtEpochMs > now }
            if (active == null || active.holderUserId == actorUserId) {
                val next =
                    CardEditLockState(
                        roomId = roomId,
                        cardId = cardId,
                        holderUserId = actorUserId,
                        acquiredAtEpochMs = now,
                        expiresAtEpochMs = now + leaseTtlMs,
                    )
                result = CardEditLockResult.Acquired(next)
                changed = true
                next
            } else {
                result =
                    CardEditLockResult.Conflict(
                        holderUserId = active.holderUserId,
                        expiresAtEpochMs = active.expiresAtEpochMs,
                    )
                active
            }
        }

        if (changed) {
            val acquired = (result as CardEditLockResult.Acquired).lock
            publishBestEffort(
                RoomBroadcastMessage.CardEditLockUpdated(
                    roomId = roomId,
                    cardId = cardId,
                    holderUserId = acquired.holderUserId,
                    expiresAtEpochMs = acquired.expiresAtEpochMs,
                ),
            )
        }
        return requireNotNull(result)
    }

    override suspend fun releaseLock(
        roomId: String,
        cardId: String,
        actorUserId: String,
    ): Boolean {
        val key = LockKey(roomId, cardId)
        var released = false
        locks.computeIfPresent(key) { _, existing ->
            if (existing.holderUserId == actorUserId) {
                released = true
                null
            } else {
                existing
            }
        }
        if (released) {
            publishBestEffort(
                RoomBroadcastMessage.CardEditLockUpdated(
                    roomId = roomId,
                    cardId = cardId,
                    holderUserId = null,
                    expiresAtEpochMs = null,
                ),
            )
        }
        return released
    }

    override suspend fun releaseAllForUser(
        roomId: String,
        actorUserId: String,
    ): Int {
        val releasedCards = mutableListOf<String>()
        locks.entries.forEach { (key, state) ->
            if (key.roomId == roomId && state.holderUserId == actorUserId && locks.remove(key, state)) {
                releasedCards += key.cardId
            }
        }
        releasedCards.forEach { cardId ->
            publishBestEffort(
                RoomBroadcastMessage.CardEditLockUpdated(
                    roomId = roomId,
                    cardId = cardId,
                    holderUserId = null,
                    expiresAtEpochMs = null,
                ),
            )
        }
        return releasedCards.size
    }

    override suspend fun releaseAllForUserAcrossRooms(actorUserId: String): Int {
        val released = mutableListOf<LockKey>()
        locks.entries.forEach { (key, state) ->
            if (state.holderUserId == actorUserId && locks.remove(key, state)) {
                released += key
            }
        }
        released.forEach { key ->
            publishBestEffort(
                RoomBroadcastMessage.CardEditLockUpdated(
                    roomId = key.roomId,
                    cardId = key.cardId,
                    holderUserId = null,
                    expiresAtEpochMs = null,
                ),
            )
        }
        return released.size
    }

    override fun getActiveLock(
        roomId: String,
        cardId: String,
    ): CardEditLockState? {
        val key = LockKey(roomId, cardId)
        val now = clockProvider.nowEpochMillis()
        val state = locks[key] ?: return null
        if (state.expiresAtEpochMs <= now) {
            locks.remove(key, state)
            return null
        }
        return state
    }

    private suspend fun publishBestEffort(message: RoomBroadcastMessage.CardEditLockUpdated) {
        try {
            roomEventBroadcaster.publish(message.roomId, message)
        } catch (ex: CancellationException) {
            throw ex
        } catch (ex: Exception) {
            logger.warn(
                "Best-effort card edit lock broadcast failed [roomId={}, cardId={}, error={}]",
                message.roomId,
                message.cardId,
                ex.javaClass.simpleName,
            )
        }
    }
}
