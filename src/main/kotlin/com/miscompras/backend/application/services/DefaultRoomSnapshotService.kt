package com.miscompras.backend.application.services

import com.miscompras.backend.contracts.common.BackendDomainException
import com.miscompras.backend.contracts.common.ClockProvider
import com.miscompras.backend.contracts.domain.CardRepository
import com.miscompras.backend.contracts.domain.MemberRepository
import com.miscompras.backend.contracts.domain.RoomRepository
import com.miscompras.backend.contracts.domain.RoomSnapshotResult
import com.miscompras.backend.contracts.domain.RoomSnapshotService
import com.miscompras.backend.contracts.domain.SettlementRepository
import com.miscompras.backend.contracts.persistence.TransactionIsolation
import com.miscompras.backend.contracts.persistence.TransactionMode
import com.miscompras.backend.contracts.persistence.TransactionRunner
import com.miscompras.core.contracts.ApiErrorCode

/**
 * Default read-only coordinator implementing [RoomSnapshotService] in a single consistent
 * `REPEATABLE_READ` transaction over [RoomRepository], [MemberRepository], [CardRepository],
 * and [SettlementRepository] to prevent torn reads and redundant membership queries.
 */
class DefaultRoomSnapshotService(
    private val transactionRunner: TransactionRunner,
    private val roomRepository: RoomRepository,
    private val memberRepository: MemberRepository,
    private val cardRepository: CardRepository,
    private val settlementRepository: SettlementRepository,
    private val clockProvider: ClockProvider,
) : RoomSnapshotService {
    override suspend fun getSnapshot(
        roomId: String,
        actorUserId: String,
        includeDeleted: Boolean,
    ): RoomSnapshotResult =
        transactionRunner.execute(
            mode = TransactionMode.ReadOnlyReplica(),
            isolation = TransactionIsolation.REPEATABLE_READ,
        ) {
            val room =
                roomRepository.findById(roomId = roomId, includeDeleted = false)
                    ?: throw BackendDomainException(
                        errorCode = ApiErrorCode.NOT_FOUND,
                        httpStatus = 404,
                        message = "Room not found.",
                    )

            memberRepository.findMember(roomId = roomId, userId = actorUserId)
                ?: throw BackendDomainException(
                    errorCode = ApiErrorCode.FORBIDDEN,
                    httpStatus = 403,
                    message = "You are not an active member of this room.",
                )

            val members = memberRepository.listActiveMembers(roomId = roomId)
            val cards = cardRepository.listByRoom(roomId = roomId, includeDeleted = includeDeleted)
            val settlements = settlementRepository.listByRoom(roomId = roomId)

            RoomSnapshotResult(
                room = room,
                members = members,
                cards = cards,
                settlements = settlements,
                snapshotSequence = room.currentSequence,
                serverTimeEpochMs = clockProvider.nowEpochMillis(),
            )
        }
}
