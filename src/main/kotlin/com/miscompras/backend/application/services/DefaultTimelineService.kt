package com.miscompras.backend.application.services

import com.miscompras.backend.contracts.common.BackendDomainException
import com.miscompras.backend.contracts.config.PaginationLimitsConfig
import com.miscompras.backend.contracts.domain.MemberRepository
import com.miscompras.backend.contracts.domain.TimelineEventRecord
import com.miscompras.backend.contracts.domain.TimelineRepository
import com.miscompras.backend.contracts.domain.TimelineService
import com.miscompras.backend.contracts.persistence.TransactionMode
import com.miscompras.backend.contracts.persistence.TransactionRunner
import com.miscompras.core.contracts.ApiErrorCode
import com.miscompras.core.contracts.SequencePageRequest
import com.miscompras.core.contracts.SequencePageResult

class DefaultTimelineService(
    private val transactionRunner: TransactionRunner,
    private val timelineRepository: TimelineRepository,
    private val memberRepository: MemberRepository,
) : TimelineService {
    override suspend fun listTimeline(
        roomId: String,
        actorUserId: String,
        page: SequencePageRequest,
        limits: PaginationLimitsConfig,
    ): SequencePageResult<TimelineEventRecord> =
        transactionRunner.execute(mode = TransactionMode.ReadOnlyReplica()) {
            memberRepository.findMember(roomId, actorUserId)
                ?: throw BackendDomainException(
                    errorCode = ApiErrorCode.FORBIDDEN,
                    httpStatus = 403,
                    message = "You are not an active member of this room.",
                )
            timelineRepository.listByRoom(roomId = roomId, page = page, limits = limits)
        }

    override suspend fun getLatestSequence(
        roomId: String,
        actorUserId: String,
    ): Long =
        transactionRunner.execute(mode = TransactionMode.ReadOnlyReplica()) {
            memberRepository.findMember(roomId, actorUserId)
                ?: throw BackendDomainException(
                    errorCode = ApiErrorCode.FORBIDDEN,
                    httpStatus = 403,
                    message = "You are not an active member of this room.",
                )
            timelineRepository.latestSequence(roomId)
        }
}
