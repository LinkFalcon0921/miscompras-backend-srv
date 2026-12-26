package com.miscompras.backend.routes

import com.miscompras.backend.contracts.domain.CreateRoomCommand
import com.miscompras.backend.contracts.domain.IdempotencyCoordinator
import com.miscompras.backend.contracts.domain.RoomService
import com.miscompras.backend.contracts.domain.UpdateRoomCommand
import com.miscompras.backend.plugins.AUTH_JWT
import com.miscompras.backend.plugins.RateLimitNames
import com.miscompras.backend.plugins.rateLimit
import com.miscompras.backend.routes.mappers.toDto
import com.miscompras.core.contracts.ApiRoutes
import com.miscompras.core.contracts.CreateRoomRequest
import com.miscompras.core.contracts.ListRoomsResponse
import com.miscompras.core.contracts.RestoreRoomRequest
import com.miscompras.core.contracts.RoomResponse
import com.miscompras.core.contracts.UpdateRoomRequest
import com.miscompras.core.models.createCoreJson
import io.ktor.http.HttpStatusCode
import io.ktor.server.auth.authenticate
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.patch
import io.ktor.server.routing.post

fun Route.roomRoutes(
    roomService: RoomService,
    idempotencyCoordinator: IdempotencyCoordinator,
    maxBodyBytes: Int,
) {
    val json = createCoreJson()

    authenticate(AUTH_JWT) {
        rateLimit(RateLimitNames.API_AUTHENTICATED) {
            get(ApiRoutes.ROOMS) {
                val principal = call.requireAuthenticatedPrincipal()
                val rooms = roomService.listRoomsForUser(userId = principal.userId)
                call.respond(HttpStatusCode.OK, ListRoomsResponse(items = rooms.map { it.toDto() }))
            }

            get(ApiRoutes.ROOM_BY_ID) {
                val principal = call.requireAuthenticatedPrincipal()
                val roomId = call.requirePathParam("roomId")
                val room = roomService.getRoom(roomId = roomId, actorUserId = principal.userId)
                call.respond(HttpStatusCode.OK, RoomResponse(room = room.toDto()))
            }
        }

        rateLimit(RateLimitNames.API_MUTATIONS) {
            post(ApiRoutes.ROOMS) {
                call.executeIdempotentJson<CreateRoomRequest, RoomResponse>(
                    coordinator = idempotencyCoordinator,
                    json = json,
                    maxBodyBytes = maxBodyBytes,
                    status = HttpStatusCode.Created,
                ) { principal, req ->
                    val created =
                        roomService.createRoom(
                            CreateRoomCommand(
                                actorUserId = principal.userId,
                                lifecycleMode = req.lifecycleMode,
                                encryptedMetadata = req.encryptedMetadata,
                                ownerEncryptedMemberKey = req.ownerEncryptedMemberKey,
                                expiresAtEpochMs = req.expiresAtEpochMs,
                            ),
                        )
                    RoomResponse(room = created.toDto())
                }
            }

            patch(ApiRoutes.ROOM_BY_ID) {
                val roomId = call.requirePathParam("roomId")
                call.executeIdempotentJson<UpdateRoomRequest, RoomResponse>(
                    coordinator = idempotencyCoordinator,
                    json = json,
                    maxBodyBytes = maxBodyBytes,
                    status = HttpStatusCode.OK,
                    validateRequest = { req -> requirePositiveExpectedVersion(req.expectedVersion) },
                ) { principal, req ->
                    val updated =
                        roomService.updateRoom(
                            UpdateRoomCommand(
                                roomId = roomId,
                                actorUserId = principal.userId,
                                expectedVersion = req.expectedVersion,
                                newStatus = req.newStatus,
                                encryptedMetadata = req.encryptedMetadata,
                                isImmutable = req.isImmutable,
                            ),
                        )
                    RoomResponse(room = updated.toDto())
                }
            }

            delete(ApiRoutes.ROOM_BY_ID) {
                val roomId = call.requirePathParam("roomId")
                val expectedVersion = call.requireExpectedVersionQuery()
                call.executeIdempotentNoBody<RoomResponse>(
                    coordinator = idempotencyCoordinator,
                    json = json,
                    status = HttpStatusCode.OK,
                ) { principal ->
                    val deleted =
                        roomService.softDeleteRoom(
                            roomId = roomId,
                            actorUserId = principal.userId,
                            expectedVersion = expectedVersion,
                        )
                    RoomResponse(room = deleted.toDto())
                }
            }

            post(ApiRoutes.ROOM_RESTORE) {
                val roomId = call.requirePathParam("roomId")
                call.executeIdempotentJson<RestoreRoomRequest, RoomResponse>(
                    coordinator = idempotencyCoordinator,
                    json = json,
                    maxBodyBytes = maxBodyBytes,
                    status = HttpStatusCode.OK,
                    validateRequest = { req -> requirePositiveExpectedVersion(req.expectedVersion) },
                ) { principal, req ->
                    val restored =
                        roomService.restoreRoom(
                            roomId = roomId,
                            actorUserId = principal.userId,
                            expectedVersion = req.expectedVersion,
                        )
                    RoomResponse(room = restored.toDto())
                }
            }
        }
    }
}
