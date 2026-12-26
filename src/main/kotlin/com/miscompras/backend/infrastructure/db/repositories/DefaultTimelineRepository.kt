package com.miscompras.backend.infrastructure.db.repositories

import com.miscompras.backend.contracts.config.PaginationLimitsConfig
import com.miscompras.backend.contracts.domain.TimelineEventRecord
import com.miscompras.backend.contracts.domain.TimelineRepository
import com.miscompras.backend.contracts.domain.requireWithin
import com.miscompras.backend.infrastructure.db.tables.TimelineEventsTable
import com.miscompras.core.contracts.SequencePageRequest
import com.miscompras.core.contracts.SequencePageResult
import com.miscompras.core.models.createCoreJson
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll

class DefaultTimelineRepository(
    private val sqlExceptionMapper: SqlExceptionMapper,
    private val json: Json = createCoreJson(),
) : TimelineRepository {
    override fun append(event: TimelineEventRecord): TimelineEventRecord =
        sqlExceptionMapper.runMapped {
            TimelineEventsTable.insert {
                it[id] = event.id
                it[roomId] = event.roomId
                it[actorUserId] = event.actorUserId
                it[sequenceNumber] = event.sequenceNumber
                it[eventType] = event.eventType
                it[targetEntityId] = event.targetEntityId
                it[encryptedPayload] = json.encodeToString(event.encryptedPayload)
                it[occurredAtEpochMs] = event.occurredAtEpochMs
            }
            event
        }

    override fun listByRoom(
        roomId: String,
        page: SequencePageRequest,
        limits: PaginationLimitsConfig,
    ): SequencePageResult<TimelineEventRecord> {
        page.requireWithin(limits)
        return sqlExceptionMapper.runMapped {
            val afterSequence = page.afterSequence
            val fetched =
                TimelineEventsTable
                    .selectAll()
                    .where {
                        if (afterSequence == null) {
                            TimelineEventsTable.roomId eq roomId
                        } else {
                            (TimelineEventsTable.roomId eq roomId) and
                                (TimelineEventsTable.sequenceNumber greater afterSequence)
                        }
                    }.orderBy(TimelineEventsTable.sequenceNumber to SortOrder.ASC)
                    .limit(page.limit + 1)
                    .map { it.toTimelineEventRecord() }

            val hasMore = fetched.size > page.limit
            val items = if (hasMore) fetched.take(page.limit) else fetched
            SequencePageResult(
                items = items,
                nextSequence = items.lastOrNull()?.sequenceNumber,
                hasMore = hasMore,
            )
        }
    }

    override fun latestSequence(roomId: String): Long =
        sqlExceptionMapper.runMapped {
            TimelineEventsTable
                .selectAll()
                .where { TimelineEventsTable.roomId eq roomId }
                .orderBy(TimelineEventsTable.sequenceNumber to SortOrder.DESC)
                .limit(1)
                .singleOrNull()
                ?.get(TimelineEventsTable.sequenceNumber)
                ?: 0L
        }

    private fun ResultRow.toTimelineEventRecord(): TimelineEventRecord =
        TimelineEventRecord(
            id = this[TimelineEventsTable.id],
            roomId = this[TimelineEventsTable.roomId],
            actorUserId = this[TimelineEventsTable.actorUserId],
            sequenceNumber = this[TimelineEventsTable.sequenceNumber],
            eventType = this[TimelineEventsTable.eventType],
            targetEntityId = this[TimelineEventsTable.targetEntityId],
            encryptedPayload = json.decodeFromString(this[TimelineEventsTable.encryptedPayload]),
            occurredAtEpochMs = this[TimelineEventsTable.occurredAtEpochMs],
        )
}
