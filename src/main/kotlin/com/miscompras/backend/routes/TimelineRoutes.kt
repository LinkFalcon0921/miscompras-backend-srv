package com.miscompras.backend.routes

import com.miscompras.backend.contracts.config.PaginationLimitsConfig
import com.miscompras.backend.contracts.domain.TimelineService
import com.miscompras.backend.plugins.AUTH_JWT
import com.miscompras.backend.plugins.RateLimitNames
import com.miscompras.backend.plugins.rateLimit
import com.miscompras.backend.routes.mappers.toDto
import com.miscompras.core.contracts.ApiQueryParams
import com.miscompras.core.contracts.ApiRoutes
import com.miscompras.core.contracts.SequencePageRequest
import com.miscompras.core.contracts.SequencePageResult
import io.ktor.http.HttpStatusCode
import io.ktor.server.auth.authenticate
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get

fun Route.timelineRoutes(
    timelineService: TimelineService,
    paginationLimits: PaginationLimitsConfig,
) {
    authenticate(AUTH_JWT) {
        rateLimit(RateLimitNames.API_AUTHENTICATED) {
            get(ApiRoutes.ROOM_TIMELINE) {
                val principal = call.requireAuthenticatedPrincipal()
                val roomId = call.requirePathParam("roomId")

                val rawAfterSequence = call.request.queryParameters[ApiQueryParams.AFTER_SEQUENCE]?.trim()
                val afterSequence =
                    if (rawAfterSequence == null) {
                        null
                    } else {
                        val parsed = rawAfterSequence.toLongOrNull()
                        if (parsed == null || parsed < 0L) {
                            throw validationError(
                                field = ApiQueryParams.AFTER_SEQUENCE,
                                code = "INVALID_AFTER_SEQUENCE",
                                message = "Query parameter '${ApiQueryParams.AFTER_SEQUENCE}' must be a non-negative integer.",
                            )
                        }
                        parsed
                    }

                val limit =
                    call.parseOptionalIntInRangeQuery(
                        name = ApiQueryParams.LIMIT,
                        min = 1,
                        max = paginationLimits.maxPageSize,
                        default = paginationLimits.defaultPageSize,
                    )

                val page =
                    timelineService.listTimeline(
                        roomId = roomId,
                        actorUserId = principal.userId,
                        page = SequencePageRequest(afterSequence = afterSequence, limit = limit),
                        limits = paginationLimits,
                    )

                call.respond(
                    HttpStatusCode.OK,
                    SequencePageResult(
                        items = page.items.map { it.toDto() },
                        nextSequence = page.nextSequence,
                        hasMore = page.hasMore,
                    ),
                )
            }
        }
    }
}
