package com.miscompras.backend.routes

import com.miscompras.backend.plugins.AUTH_JWT
import com.miscompras.backend.plugins.RateLimitBuckets
import com.miscompras.core.models.RoomEvent
import com.miscompras.core.models.RoomEventEnvelope
import com.miscompras.core.models.createCoreJson
import io.ktor.http.HttpStatusCode
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.jwt.JWTPrincipal
import io.ktor.server.auth.principal
import io.ktor.server.plugins.ratelimit.rateLimit
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.route
import io.ktor.server.sse.sse
import io.ktor.sse.ServerSentEvent
import kotlinx.datetime.Clock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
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
        rateLimit(RateLimitBuckets.DEFAULT) {
            authenticate(AUTH_JWT) {
                get("/ping") {
                    val subject = call.principal<JWTPrincipal>()?.payload?.subject.orEmpty()
                    call.respond(
                        status = HttpStatusCode.OK,
                        message =
                            SystemPingResponse(
                                status = "OK",
                                subject = subject,
                                timestamp = Clock.System.now().toString(),
                            ),
                    )
                }
            }

            sse("/sse-ping") {
                val now = Clock.System.now()
                val envelope =
                    RoomEventEnvelope(
                        eventId = UUID.randomUUID().toString(),
                        roomId = "system",
                        timestamp = now,
                        event = RoomEvent.Heartbeat(timestamp = now),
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
