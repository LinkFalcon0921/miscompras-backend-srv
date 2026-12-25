package com.miscompras.backend.routes

import com.miscompras.backend.plugins.AUTH_JWT
import com.miscompras.backend.plugins.AuthenticatedUserPrincipal
import com.miscompras.backend.plugins.RateLimitNames
import com.miscompras.core.contracts.RoomEvent
import com.miscompras.core.contracts.RoomEventEnvelope
import com.miscompras.core.models.createCoreJson
import io.ktor.http.HttpStatusCode
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.plugins.ratelimit.rateLimit
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.route
import io.ktor.server.sse.sse
import io.ktor.sse.ServerSentEvent
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.time.Instant
import java.util.UUID

@Serializable
data class SystemPingResponse(
    val status: String,
    val subject: String,
    val timestamp: String,
)

fun Route.systemRoutes() {
    val json = createCoreJson()

    route("/api/v1/system") {
        authenticate(AUTH_JWT) {
            rateLimit(RateLimitNames.API_AUTHENTICATED) {
                get("/ping") {
                    val subject =
                        call
                            .principal<AuthenticatedUserPrincipal>()
                            ?.userId
                            .orEmpty()
                    call.respond(
                        status = HttpStatusCode.OK,
                        message =
                            SystemPingResponse(
                                status = "OK",
                                subject = subject,
                                timestamp = Instant.now().toString(),
                            ),
                    )
                }
            }
        }

        rateLimit(RateLimitNames.API_AUTHENTICATED) {
            sse("/sse-ping") {
                val nowIso = Instant.now().toString()
                val envelope =
                    RoomEventEnvelope(
                        eventId = UUID.randomUUID().toString(),
                        sequenceNumber = 0L,
                        roomId = "system",
                        timestampUtc = nowIso,
                        event = RoomEvent.Heartbeat(serverTimeUtc = nowIso),
                    )
                send(
                    ServerSentEvent(
                        data = json.encodeToString(envelope),
                        event = "heartbeat",
                        id = envelope.eventId,
                    ),
                )
            }
        }
    }
}
