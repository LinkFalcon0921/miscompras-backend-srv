package com.miscompras.backend.routes

import com.miscompras.backend.contracts.common.BackendDomainException
import com.miscompras.backend.contracts.realtime.AuthorizedSseSession
import com.miscompras.backend.contracts.realtime.RoomRealtimeService
import com.miscompras.backend.contracts.realtime.SseStreamFrame
import com.miscompras.backend.errors.isClientDisconnect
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.takeWhile
import kotlinx.serialization.encodeToString
import org.slf4j.LoggerFactory

private val logger = LoggerFactory.getLogger("com.miscompras.backend.routes.RoomSseRoutes")
private val AuthorizedSseSessionKey = AttributeKey<AuthorizedSseSession>("AuthorizedSseSession")
private val CLIENT_DISCONNECT_MESSAGES =
    listOf(
        "Channel was cancelled",
        "Broken pipe",
        "Connection reset",
    )

private class RoomSseAdmissionConfig {
    lateinit var roomRealtimeService: RoomRealtimeService
    var isRealtimeEnabled: () -> Boolean = { true }
}

/**
 * Route-scoped pre-SSE admission plugin executing after JWT authentication and distributed
 * rate limiting, BEFORE Ktor's `sse { ... }` handler commits HTTP `200 text/event-stream`.
 *
 * Ensures unauthorized/invalid/disabled requests map cleanly through `StatusPages` to JSON `403`/`404`/`422`/`503`.
 */
private val RoomSseAdmissionPlugin =
    createRouteScopedPlugin(
        name = "RoomSseAdmissionPlugin",
        createConfiguration = ::RoomSseAdmissionConfig,
    ) {
        val service = pluginConfig.roomRealtimeService
        val isRealtimeEnabled = pluginConfig.isRealtimeEnabled
        on(AuthenticationChecked) { call ->
            if (!isRealtimeEnabled()) {
                throw BackendDomainException(
                    errorCode = ApiErrorCode.SERVICE_UNAVAILABLE,
                    httpStatus = 503,
                    message = "Real-time SSE streaming is temporarily disabled.",
                    retryable = true,
                )
            }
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

fun Route.roomSseRoutes(
    roomRealtimeService: RoomRealtimeService,
    isRealtimeEnabled: () -> Boolean = { true },
) {
    val json = createCoreJson()

    authenticate(AUTH_JWT) {
        rateLimit(RateLimitNames.API_AUTHENTICATED) {
            route(ApiRoutes.ROOM_STREAM) {
                install(RoomSseAdmissionPlugin) {
                    this.roomRealtimeService = roomRealtimeService
                    this.isRealtimeEnabled = isRealtimeEnabled
                }
                sse {
                    val session = call.attributes[AuthorizedSseSessionKey]
                    roomRealtimeService
                        .streamEvents(session)
                        .takeWhile { frame ->
                            val event =
                                when (frame) {
                                    is SseStreamFrame.TimelineEvent ->
                                        ServerSentEvent(
                                            data = json.encodeToString(frame.envelope),
                                            event = SseEventNames.TIMELINE_EVENT,
                                            id = frame.envelope.sequenceNumber.toString(),
                                        )

                                    is SseStreamFrame.ResyncRequired ->
                                        ServerSentEvent(
                                            data = json.encodeToString(frame.payload),
                                            event = SseEventNames.RESYNC_REQUIRED,
                                            id = frame.payload.latestSequence.toString(),
                                        )

                                    is SseStreamFrame.Heartbeat ->
                                        ServerSentEvent(
                                            data = json.encodeToString(frame.payload),
                                            event = SseEventNames.HEARTBEAT,
                                        )

                                    is SseStreamFrame.CardEditLock ->
                                        ServerSentEvent(
                                            data = json.encodeToString(frame.payload),
                                            event = "card_edit_lock",
                                        )

                                    is SseStreamFrame.SessionExpiringSoon ->
                                        ServerSentEvent(
                                            data = json.encodeToString(frame.payload),
                                            event = "session_expiring_soon",
                                        )
                                }
                            sendSseEventHandlingDisconnect(
                                roomId = session.roomId,
                                userId = session.actorUserId,
                            ) {
                                send(event)
                            }
                        }.collect()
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

internal suspend fun sendSseEventHandlingDisconnect(
    roomId: String,
    userId: String,
    sendBlock: suspend () -> Unit,
): Boolean =
    try {
        sendBlock()
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        if (e.isClientDisconnect()) {
            logger.debug(
                "SSE client disconnected gracefully [roomId={}, userId={}].",
                roomId,
                userId,
            )
            false
        } else {
            throw e
        }
    }

private fun String?.isDisconnectMessage(): Boolean {
    val msg = this ?: return false
    return CLIENT_DISCONNECT_MESSAGES.any { marker -> msg.contains(marker, ignoreCase = true) }
}
