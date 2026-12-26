package com.miscompras.backend.routes

import com.miscompras.backend.contracts.domain.RoomSnapshotService
import com.miscompras.backend.plugins.AUTH_JWT
import com.miscompras.backend.plugins.RateLimitNames
import com.miscompras.backend.plugins.rateLimit
import com.miscompras.backend.routes.mappers.toResponse
import com.miscompras.core.contracts.ApiQueryParams
import com.miscompras.core.contracts.ApiRoutes
import io.ktor.http.HttpStatusCode
import io.ktor.server.auth.authenticate
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get

/**
 * Exposes `GET /v1/rooms/{roomId}/snapshot` (`ApiRoutes.ROOM_SNAPSHOT`) returning a consistent
 * point-in-time Zero-Knowledge snapshot (`GetRoomSnapshotResponse` from `core:0.8.0`).
 */
fun Route.roomSnapshotRoutes(roomSnapshotService: RoomSnapshotService) {
    authenticate(AUTH_JWT) {
        rateLimit(RateLimitNames.API_AUTHENTICATED) {
            get(ApiRoutes.ROOM_SNAPSHOT) {
                val principal = call.requireAuthenticatedPrincipal()
                val roomId = call.requirePathParam("roomId")
                val includeDeleted = call.parseStrictBooleanQuery(ApiQueryParams.INCLUDE_DELETED, default = false)
                val snapshot =
                    roomSnapshotService.getSnapshot(
                        roomId = roomId,
                        actorUserId = principal.userId,
                        includeDeleted = includeDeleted,
                    )
                call.respond(HttpStatusCode.OK, snapshot.toResponse())
            }
        }
    }
}
