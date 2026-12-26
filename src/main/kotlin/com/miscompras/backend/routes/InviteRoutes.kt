package com.miscompras.backend.routes

import com.miscompras.backend.contracts.domain.CreateInviteCommand
import com.miscompras.backend.contracts.domain.IdempotencyCoordinator
import com.miscompras.backend.contracts.domain.InviteService
import com.miscompras.backend.contracts.domain.RedeemInviteCommand
import com.miscompras.backend.plugins.AUTH_JWT
import com.miscompras.backend.plugins.RateLimitNames
import com.miscompras.backend.plugins.rateLimit
import com.miscompras.backend.routes.mappers.toSummaryDto
import com.miscompras.core.contracts.ApiRoutes
import com.miscompras.core.contracts.CreateInviteRequest
import com.miscompras.core.contracts.CreatedInviteResponse
import com.miscompras.core.contracts.ListInvitesResponse
import com.miscompras.core.contracts.RedeemInviteRequest
import com.miscompras.core.contracts.RedeemedInviteResponse
import com.miscompras.core.models.createCoreJson
import io.ktor.http.HttpStatusCode
import io.ktor.server.auth.authenticate
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post

fun Route.inviteRoutes(
    inviteService: InviteService,
    idempotencyCoordinator: IdempotencyCoordinator,
    maxBodyBytes: Int,
) {
    val json = createCoreJson()

    authenticate(AUTH_JWT) {
        rateLimit(RateLimitNames.API_AUTHENTICATED) {
            get(ApiRoutes.ROOM_INVITES) {
                val principal = call.requireAuthenticatedPrincipal()
                val roomId = call.requirePathParam("roomId")
                val invites = inviteService.listInvites(roomId = roomId, actorUserId = principal.userId)
                call.respond(
                    HttpStatusCode.OK,
                    ListInvitesResponse(items = invites.map { it.toSummaryDto() }),
                )
            }
        }

        rateLimit(RateLimitNames.API_MUTATIONS) {
            post(ApiRoutes.ROOM_INVITES) {
                val roomId = call.requirePathParam("roomId")
                call.executeIdempotentJson<CreateInviteRequest, CreatedInviteResponse>(
                    coordinator = idempotencyCoordinator,
                    json = json,
                    maxBodyBytes = maxBodyBytes,
                    status = HttpStatusCode.Created,
                    completedTtlSecondsOverride = INVITE_CREATE_IDEMPOTENCY_TTL_SECONDS,
                ) { principal, req ->
                    val created =
                        inviteService.createInvite(
                            CreateInviteCommand(
                                roomId = roomId,
                                actorUserId = principal.userId,
                                maxUses = req.maxUses,
                                ttlSeconds = req.ttlSeconds,
                            ),
                        )
                    CreatedInviteResponse(
                        invite = created.invite.toSummaryDto(),
                        rawToken = created.rawToken,
                    )
                }
            }

            delete(ApiRoutes.ROOM_INVITE_BY_ID) {
                val roomId = call.requirePathParam("roomId")
                val inviteId = call.requirePathParam("inviteId")
                call.executeIdempotentNoContent(
                    coordinator = idempotencyCoordinator,
                ) { principal ->
                    inviteService.revokeInvite(
                        roomId = roomId,
                        inviteId = inviteId,
                        actorUserId = principal.userId,
                    )
                }
            }
        }

        rateLimit(RateLimitNames.AUTH_STRICT) {
            post(ApiRoutes.INVITE_REDEEM) {
                call.executeIdempotentJson<RedeemInviteRequest, RedeemedInviteResponse>(
                    coordinator = idempotencyCoordinator,
                    json = json,
                    maxBodyBytes = maxBodyBytes,
                    status = HttpStatusCode.OK,
                ) { principal, req ->
                    val redeemed =
                        inviteService.redeemInvite(
                            RedeemInviteCommand(
                                rawToken = req.rawToken,
                                actorUserId = principal.userId,
                                encryptedMemberKey = req.encryptedMemberKey,
                                timelineEventPayload = req.timelineEventPayload,
                            ),
                        )
                    RedeemedInviteResponse(
                        invite = redeemed.invite.toSummaryDto(),
                        member = redeemed.member.toSummaryDto(),
                    )
                }
            }
        }
    }
}
