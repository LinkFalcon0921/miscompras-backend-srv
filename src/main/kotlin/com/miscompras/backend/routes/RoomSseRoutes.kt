package com.miscompras.backend.routes

import com.miscompras.backend.contracts.common.BackendDomainException
import com.miscompras.backend.contracts.realtime.AuthorizedSseSession
import com.miscompras.backend.contracts.realtime.RoomRealtimeService
import com.miscompras.backend.contracts.realtime.SseStreamFrame
import com.miscompras.backend.plugins.AUTH_JWT
import com.miscompras.backend.plugins.AuthenticatedUserPrincipal
import com.miscompras.backend.plugins.RateLimitNames
import com.miscompras.backend.plugins.rateLimit
import com.miscompras.core.contracts.ApiErrorCode
import com.miscompras.core.contracts.ApiHeaders
import com.miscompras.core.contracts.ApiQueryParams
import com.miscompras.core.contracts.ApiRoutes
import com.miscompras.core.contracts.SseEventNames
import com.miscompras.core.models.createCoreJson
import io.ktor.http.HttpHeaders
import io.ktor.server.application.createRouteScopedPlugin
import io.ktor.server.auth.AuthenticationChecked
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.response.header
import io.ktor.server.routing.Route
import io.ktor.server.routing.route
import io.ktor.server.sse.sse
import io.ktor.sse.ServerSentEvent
import io.ktor.util.AttributeKey
import kotlinx.serialization.encodeToString

private val AuthorizedSseSessionKey = AttributeKey<AuthorizedSseSession>("AuthorizedSseSession")

private class RoomSseAdmissionConfig {
    lateinit var roomRealtimeService: RoomRealtimeService
}

/**
 * Route-scoped pre-SSE admission plugin executing after JWT authentication and distributed
 * rate limiting, BEFORE Ktor's `sse { ... }` handler commits HTTP `200 text/event-stream`.
 *
 * Ensures unauthorized/invalid requests map cleanly through `StatusPages` to JSON `403`/`404`/`422`.
 */
private val RoomSseAdmissionPlugin =
    createRouteScopedPlugin(
        name = "RoomSseAdmissionPlugin",
        createConfiguration = ::RoomSseAdmissionConfig,
    ) {
        val service = pluginConfig.roomRealtimeService
        on(AuthenticationChecked) { call ->
            val principal = call.principal<AuthenticatedUserPrincipal>() ?: return@on
            val roomId = call.parameters["roomId"]?.trim().orEmpty()
            val requestedAfterSequence =
                parseSseCursor(
                    lastEventId = call.request.headers[ApiHeaders.LAST_EVENT_ID],
                    afterSequenceQuery = call.request.queryParameters[ApiQueryParams.AFTER_SEQUENCE],
                )

            val session =
                service.authorizeStream(
                    roomId = roomId,
                    actorUserId = principal.userId,
                    requestedAfterSequence = requestedAfterSequence,
                )

            call.attributes.put(AuthorizedSseSessionKey, session)
            call.response.header(HttpHeaders.CacheControl, "no-cache")
            call.response.header("X-Accel-Buffering", "no")
        }
    }

fun Route.roomSseRoutes(roomRealtimeService: RoomRealtimeService) {
    val json = createCoreJson()

    authenticate(AUTH_JWT) {
        rateLimit(RateLimitNames.API_AUTHENTICATED) {
            route(ApiRoutes.ROOM_STREAM) {
                install(RoomSseAdmissionPlugin) {
                    this.roomRealtimeService = roomRealtimeService
                }
                sse {
                    val session = call.attributes[AuthorizedSseSessionKey]
                    roomRealtimeService.streamEvents(session).collect { frame ->
                        when (frame) {
                            is SseStreamFrame.TimelineEvent -> {
                                send(
                                    ServerSentEvent(
                                        data = json.encodeToString(frame.envelope),
                                        event = SseEventNames.TIMELINE_EVENT,
                                        id = frame.envelope.sequenceNumber.toString(),
                                    ),
                                )
                            }

                            is SseStreamFrame.ResyncRequired -> {
                                send(
                                    ServerSentEvent(
                                        data = json.encodeToString(frame.payload),
                                        event = SseEventNames.RESYNC_REQUIRED,
                                        id = frame.payload.latestSequence.toString(),
                                    ),
                                )
                            }

                            is SseStreamFrame.Heartbeat -> {
                                send(
                                    ServerSentEvent(
                                        data = json.encodeToString(frame.payload),
                                        event = SseEventNames.HEARTBEAT,
                                    ),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun parseSseCursor(
    lastEventId: String?,
    afterSequenceQuery: String?,
): Long? {
    val rawCursor =
        lastEventId?.trim()?.takeIf { it.isNotEmpty() }
            ?: afterSequenceQuery?.trim()?.takeIf { it.isNotEmpty() }
            ?: return null

    val parsed = rawCursor.toLongOrNull()
    if (parsed == null || parsed < 0L) {
        throw BackendDomainException(
            errorCode = ApiErrorCode.VALIDATION_ERROR,
            httpStatus = 422,
            message = "Invalid SSE cursor value; expected a non-negative integer sequence.",
        )
    }
    return parsed
}
