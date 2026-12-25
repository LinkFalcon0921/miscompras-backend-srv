package com.miscompras.backend.routes

import com.miscompras.backend.contracts.domain.IdempotencyCoordinator
import com.miscompras.backend.contracts.domain.MemberService
import com.miscompras.backend.plugins.AUTH_JWT
import com.miscompras.backend.plugins.RateLimitNames
import com.miscompras.backend.plugins.rateLimit
import com.miscompras.backend.routes.mappers.toSummaryDto
import com.miscompras.core.contracts.ApiRoutes
import com.miscompras.core.contracts.ListRoomMembersResponse
import com.miscompras.core.contracts.RoomMemberResponse
import com.miscompras.core.contracts.UpdateMemberPaymentRequest
import com.miscompras.core.contracts.UpdateMemberRolesRequest
import com.miscompras.core.models.createCoreJson
import io.ktor.http.HttpStatusCode
import io.ktor.server.auth.authenticate
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.patch

fun Route.memberRoutes(
    memberService: MemberService,
    idempotencyCoordinator: IdempotencyCoordinator,
    maxBodyBytes: Int,
) {
    val json = createCoreJson()

    authenticate(AUTH_JWT) {
        rateLimit(RateLimitNames.API_AUTHENTICATED) {
            get(ApiRoutes.ROOM_MEMBERS) {
                val principal = call.requireAuthenticatedPrincipal()
                val roomId = call.requirePathParam("roomId")
                val members = memberService.listActiveMembers(roomId = roomId, actorUserId = principal.userId)
                call.respond(
                    HttpStatusCode.OK,
                    ListRoomMembersResponse(items = members.map { it.toSummaryDto() }),
                )
            }
        }

        rateLimit(RateLimitNames.API_MUTATIONS) {
            patch(ApiRoutes.ROOM_MEMBER_ROLES) {
                val roomId = call.requirePathParam("roomId")
                val targetUserId = call.requirePathParam("userId")
                call.executeIdempotentJson<UpdateMemberRolesRequest, RoomMemberResponse>(
                    coordinator = idempotencyCoordinator,
                    json = json,
                    maxBodyBytes = maxBodyBytes,
                    status = HttpStatusCode.OK,
                ) { principal, req ->
                    val updated =
                        memberService.updateMemberRoles(
                            roomId = roomId,
                            actorUserId = principal.userId,
                            targetUserId = targetUserId,
                            permissionRole = req.permissionRole,
                            operationalRole = req.operationalRole,
                        )
                    RoomMemberResponse(member = updated.toSummaryDto())
                }
            }

            patch(ApiRoutes.ROOM_MEMBER_PAYMENT) {
                val roomId = call.requirePathParam("roomId")
                val targetUserId = call.requirePathParam("userId")
                call.executeIdempotentJson<UpdateMemberPaymentRequest, RoomMemberResponse>(
                    coordinator = idempotencyCoordinator,
                    json = json,
                    maxBodyBytes = maxBodyBytes,
                    status = HttpStatusCode.OK,
                ) { principal, req ->
                    val updated =
                        memberService.updateMemberPayment(
                            roomId = roomId,
                            actorUserId = principal.userId,
                            targetUserId = targetUserId,
                            paymentStatus = req.paymentStatus,
                            paymentProofBlobId = req.paymentProofBlobId,
                        )
                    RoomMemberResponse(member = updated.toSummaryDto())
                }
            }

            delete(ApiRoutes.ROOM_MEMBER_BY_ID) {
                val roomId = call.requirePathParam("roomId")
                val targetUserId = call.requirePathParam("userId")
                call.executeIdempotentNoContent(
                    coordinator = idempotencyCoordinator,
                ) { principal ->
                    memberService.removeOrLeaveMember(
                        roomId = roomId,
                        actorUserId = principal.userId,
                        targetUserId = targetUserId,
                    )
                }
            }
        }
    }
}
