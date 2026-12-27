package com.miscompras.backend.routes

import com.miscompras.backend.contracts.auth.AnonymousSessionRequest
import com.miscompras.backend.contracts.auth.AnonymousSessionService
import com.miscompras.backend.contracts.auth.RefreshTokenRequest
import com.miscompras.backend.plugins.AUTH_JWT
import com.miscompras.backend.plugins.RateLimitNames
import com.miscompras.backend.plugins.rateLimit
import io.ktor.http.HttpStatusCode
import io.ktor.server.auth.authenticate
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.post
import io.ktor.server.routing.route

/**
 * Exposes `/v1/auth/anonymous`, `/v1/auth/refresh`, and `/v1/auth/logout` endpoints (`0.8.0`).
 */
fun Route.anonymousAuthRoutes(anonymousSessionService: AnonymousSessionService) {
    route("/v1/auth") {
        rateLimit(RateLimitNames.AUTH_ANONYMOUS) {
            post("/anonymous") {
                val request = call.receive<AnonymousSessionRequest>()
                val session = anonymousSessionService.createOrResumeAnonymous(request)
                call.respond(HttpStatusCode.OK, session)
            }
        }

        rateLimit(RateLimitNames.AUTH_STRICT) {
            post("/refresh") {
                val request = call.receive<RefreshTokenRequest>()
                val session = anonymousSessionService.refreshSession(request)
                call.respond(HttpStatusCode.OK, session)
            }
        }

        authenticate(AUTH_JWT) {
            rateLimit(RateLimitNames.AUTH_STRICT) {
                post("/logout") {
                    val principal = call.requireAuthenticatedPrincipal()
                    val result = anonymousSessionService.logout(principal.userId)
                    call.respond(HttpStatusCode.OK, result)
                }
            }
        }
    }
}
