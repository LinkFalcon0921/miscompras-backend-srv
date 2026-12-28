package com.miscompras.backend.application.services

import com.miscompras.backend.contracts.auth.AnonymousSessionExpirationHandler
import com.miscompras.backend.contracts.domain.MemberRepository
import com.miscompras.backend.contracts.domain.RoomRepository
import com.miscompras.backend.contracts.persistence.TransactionMode
import com.miscompras.backend.contracts.persistence.TransactionRunner
import com.miscompras.backend.contracts.realtime.CardEditLockService
import com.miscompras.core.models.RoomState
import org.slf4j.LoggerFactory

/**
 * Default [AnonymousSessionExpirationHandler] enforcing collaborative room rules on expiry (`0.8.2`):
 * - Always releases active `card_edit_lock` leases across all rooms for the expired user.
 * - Leaves rooms with other active members intact (`ACTIVE`).
 * - Transitions solo-creator rooms (`ownerUserId == userId` and `activeMembers <= 1`) idempotently
 *   to [RoomState.ARCHIVED] without requiring a `V5` schema migration.
 */
class DefaultAnonymousSessionExpirationHandler(
    private val transactionRunner: TransactionRunner,
    private val roomRepository: RoomRepository,
    private val memberRepository: MemberRepository,
    private val cardEditLockService: CardEditLockService,
) : AnonymousSessionExpirationHandler {
    private val logger = LoggerFactory.getLogger(DefaultAnonymousSessionExpirationHandler::class.java)

    override suspend fun handleExpiredSession(
        userId: String,
        nowEpochMs: Long,
    ) {
        val releasedLocks = cardEditLockService.releaseAllForUserAcrossRooms(userId)
        val archivedRooms =
            transactionRunner.execute(TransactionMode.ReadWrite) {
                val ownedRooms =
                    roomRepository
                        .listByUserId(userId = userId, includeDeleted = false)
                        .filter { it.ownerUserId == userId && it.status == RoomState.ACTIVE && it.deletedAtEpochMs == null }

                var archived = 0
                ownedRooms.forEach { room ->
                    val activeMembers = memberRepository.listActiveMembers(room.id)
                    if (activeMembers.size <= 1) {
                        roomRepository.update(
                            roomId = room.id,
                            expectedVersion = room.version,
                            status = RoomState.ARCHIVED,
                            updatedAtEpochMs = nowEpochMs,
                        )
                        archived += 1
                    }
                }
                archived
            }

        if (releasedLocks > 0 || archivedRooms > 0) {
            logger.info(
                "Handled expired anonymous session [userId={}, releasedLocks={}, archivedSoloRooms={}].",
                userId,
                releasedLocks,
                archivedRooms,
            )
        }
    }
}
