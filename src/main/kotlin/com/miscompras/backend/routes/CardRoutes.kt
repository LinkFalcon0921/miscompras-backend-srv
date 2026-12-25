package com.miscompras.backend.routes

import com.miscompras.backend.contracts.domain.CardService
import com.miscompras.backend.contracts.domain.CreateCardCommand
import com.miscompras.backend.contracts.domain.IdempotencyCoordinator
import com.miscompras.backend.contracts.domain.UpdateCardCommand
import com.miscompras.backend.plugins.AUTH_JWT
import com.miscompras.backend.plugins.RateLimitNames
import com.miscompras.backend.plugins.rateLimit
import com.miscompras.backend.routes.mappers.toDto
import com.miscompras.core.contracts.ApiQueryParams
import com.miscompras.core.contracts.ApiRoutes
import com.miscompras.core.contracts.CardResponse
import com.miscompras.core.contracts.CreateCardPayloadRequest
import com.miscompras.core.contracts.ListCardsResponse
import com.miscompras.core.contracts.RestoreCardRequest
import com.miscompras.core.contracts.UpdateCardPayloadRequest
import com.miscompras.core.models.createCoreJson
import io.ktor.http.HttpStatusCode
import io.ktor.server.auth.authenticate
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.patch
import io.ktor.server.routing.post

fun Route.cardRoutes(
    cardService: CardService,
    idempotencyCoordinator: IdempotencyCoordinator,
    maxBodyBytes: Int,
) {
    val json = createCoreJson()

    authenticate(AUTH_JWT) {
        rateLimit(RateLimitNames.API_AUTHENTICATED) {
            get(ApiRoutes.ROOM_CARDS) {
                val principal = call.requireAuthenticatedPrincipal()
                val roomId = call.requirePathParam("roomId")
                val includeDeleted = call.parseStrictBooleanQuery(ApiQueryParams.INCLUDE_DELETED, default = false)
                val cards =
                    cardService.listCards(
                        roomId = roomId,
                        actorUserId = principal.userId,
                        includeDeleted = includeDeleted,
                    )
                call.respond(HttpStatusCode.OK, ListCardsResponse(items = cards.map { it.toDto() }))
            }

            get(ApiRoutes.ROOM_CARD_BY_ID) {
                val principal = call.requireAuthenticatedPrincipal()
                val roomId = call.requirePathParam("roomId")
                val cardId = call.requirePathParam("cardId")
                val card =
                    cardService.getCard(
                        roomId = roomId,
                        cardId = cardId,
                        actorUserId = principal.userId,
                    )
                call.respond(HttpStatusCode.OK, CardResponse(card = card.toDto()))
            }
        }

        rateLimit(RateLimitNames.API_MUTATIONS) {
            post(ApiRoutes.ROOM_CARDS) {
                val roomId = call.requirePathParam("roomId")
                call.executeIdempotentJson<CreateCardPayloadRequest, CardResponse>(
                    coordinator = idempotencyCoordinator,
                    json = json,
                    maxBodyBytes = maxBodyBytes,
                    status = HttpStatusCode.Created,
                ) { principal, req ->
                    val created =
                        cardService.createCard(
                            CreateCardCommand(
                                roomId = roomId,
                                actorUserId = principal.userId,
                                encryptedEnvelope = req.encryptedEnvelope,
                            ),
                        )
                    CardResponse(card = created.toDto())
                }
            }

            patch(ApiRoutes.ROOM_CARD_BY_ID) {
                val roomId = call.requirePathParam("roomId")
                val cardId = call.requirePathParam("cardId")
                call.executeIdempotentJson<UpdateCardPayloadRequest, CardResponse>(
                    coordinator = idempotencyCoordinator,
                    json = json,
                    maxBodyBytes = maxBodyBytes,
                    status = HttpStatusCode.OK,
                    validateRequest = { req -> requirePositiveExpectedVersion(req.expectedVersion) },
                ) { principal, req ->
                    val updated =
                        cardService.updateCard(
                            UpdateCardCommand(
                                roomId = roomId,
                                cardId = cardId,
                                actorUserId = principal.userId,
                                expectedVersion = req.expectedVersion,
                                encryptedEnvelope = req.encryptedEnvelope,
                            ),
                        )
                    CardResponse(card = updated.toDto())
                }
            }

            delete(ApiRoutes.ROOM_CARD_BY_ID) {
                val roomId = call.requirePathParam("roomId")
                val cardId = call.requirePathParam("cardId")
                val expectedVersion = call.requireExpectedVersionQuery()
                call.executeIdempotentNoBody<CardResponse>(
                    coordinator = idempotencyCoordinator,
                    json = json,
                    status = HttpStatusCode.OK,
                ) { principal ->
                    val deleted =
                        cardService.softDeleteCard(
                            roomId = roomId,
                            cardId = cardId,
                            actorUserId = principal.userId,
                            expectedVersion = expectedVersion,
                        )
                    CardResponse(card = deleted.toDto())
                }
            }

            post(ApiRoutes.ROOM_CARD_RESTORE) {
                val roomId = call.requirePathParam("roomId")
                val cardId = call.requirePathParam("cardId")
                call.executeIdempotentJson<RestoreCardRequest, CardResponse>(
                    coordinator = idempotencyCoordinator,
                    json = json,
                    maxBodyBytes = maxBodyBytes,
                    status = HttpStatusCode.OK,
                    validateRequest = { req -> requirePositiveExpectedVersion(req.expectedVersion) },
                ) { principal, req ->
                    val restored =
                        cardService.restoreCard(
                            roomId = roomId,
                            cardId = cardId,
                            actorUserId = principal.userId,
                            expectedVersion = req.expectedVersion,
                        )
                    CardResponse(card = restored.toDto())
                }
            }
        }
    }
}
