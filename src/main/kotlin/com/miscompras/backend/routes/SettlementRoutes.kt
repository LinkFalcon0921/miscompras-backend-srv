package com.miscompras.backend.routes

import com.miscompras.backend.contracts.domain.CreateSettlementCommand
import com.miscompras.backend.contracts.domain.IdempotencyCoordinator
import com.miscompras.backend.contracts.domain.SettlementService
import com.miscompras.backend.contracts.domain.UpdateSettlementCommand
import com.miscompras.backend.plugins.AUTH_JWT
import com.miscompras.backend.plugins.RateLimitNames
import com.miscompras.backend.plugins.rateLimit
import com.miscompras.backend.routes.mappers.toDto
import com.miscompras.core.contracts.ApiRoutes
import com.miscompras.core.contracts.CreateSettlementRequest
import com.miscompras.core.contracts.ListSettlementsResponse
import com.miscompras.core.contracts.SettlementResponse
import com.miscompras.core.contracts.UpdateSettlementRequest
import com.miscompras.core.models.createCoreJson
import io.ktor.http.HttpStatusCode
import io.ktor.server.auth.authenticate
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.patch
import io.ktor.server.routing.post

fun Route.settlementRoutes(
    settlementService: SettlementService,
    idempotencyCoordinator: IdempotencyCoordinator,
    maxBodyBytes: Int,
) {
    val json = createCoreJson()

    authenticate(AUTH_JWT) {
        rateLimit(RateLimitNames.API_AUTHENTICATED) {
            get(ApiRoutes.ROOM_SETTLEMENTS) {
                val principal = call.requireAuthenticatedPrincipal()
                val roomId = call.requirePathParam("roomId")
                val paymentStatus = call.parseOptionalPaymentStatusQuery()
                val settlements =
                    settlementService.listSettlements(
                        roomId = roomId,
                        actorUserId = principal.userId,
                        paymentStatus = paymentStatus,
                    )
                call.respond(
                    HttpStatusCode.OK,
                    ListSettlementsResponse(items = settlements.map { it.toDto() }),
                )
            }

            get(ApiRoutes.ROOM_SETTLEMENT_BY_ID) {
                val principal = call.requireAuthenticatedPrincipal()
                val roomId = call.requirePathParam("roomId")
                val settlementId = call.requirePathParam("settlementId")
                val settlement =
                    settlementService.getSettlement(
                        roomId = roomId,
                        settlementId = settlementId,
                        actorUserId = principal.userId,
                    )
                call.respond(HttpStatusCode.OK, SettlementResponse(settlement = settlement.toDto()))
            }
        }

        rateLimit(RateLimitNames.API_MUTATIONS) {
            post(ApiRoutes.ROOM_SETTLEMENTS) {
                val roomId = call.requirePathParam("roomId")
                call.executeIdempotentJson<CreateSettlementRequest, SettlementResponse>(
                    coordinator = idempotencyCoordinator,
                    json = json,
                    maxBodyBytes = maxBodyBytes,
                    status = HttpStatusCode.Created,
                ) { principal, req ->
                    val created =
                        settlementService.createSettlement(
                            CreateSettlementCommand(
                                roomId = roomId,
                                actorUserId = principal.userId,
                                payerUserId = req.payerUserId,
                                payeeUserId = req.payeeUserId,
                                encryptedSummary = req.encryptedSummary,
                            ),
                        )
                    SettlementResponse(settlement = created.toDto())
                }
            }

            patch(ApiRoutes.ROOM_SETTLEMENT_BY_ID) {
                val roomId = call.requirePathParam("roomId")
                val settlementId = call.requirePathParam("settlementId")
                call.executeIdempotentJson<UpdateSettlementRequest, SettlementResponse>(
                    coordinator = idempotencyCoordinator,
                    json = json,
                    maxBodyBytes = maxBodyBytes,
                    status = HttpStatusCode.OK,
                    validateRequest = { req -> requirePositiveExpectedVersion(req.expectedVersion) },
                ) { principal, req ->
                    val updated =
                        settlementService.updateSettlement(
                            UpdateSettlementCommand(
                                roomId = roomId,
                                settlementId = settlementId,
                                actorUserId = principal.userId,
                                expectedVersion = req.expectedVersion,
                                paymentStatus = req.paymentStatus,
                                encryptedSummary = req.encryptedSummary,
                                markImmutable = req.markImmutable,
                            ),
                        )
                    SettlementResponse(settlement = updated.toDto())
                }
            }
        }
    }
}
