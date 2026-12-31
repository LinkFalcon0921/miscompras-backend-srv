package com.miscompras.backend.routes

import com.miscompras.backend.contracts.auth.OidcExchangeRequest
import com.miscompras.backend.contracts.auth.OidcRefreshRequest
import com.miscompras.backend.contracts.auth.RauthyOidcAuthService
import com.miscompras.backend.plugins.RateLimitNames
import com.miscompras.backend.plugins.rateLimit
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.response.respondRedirect
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route

/**
 * Exposes Rauthy OIDC BFF endpoints (`0.8.4`):
 * - `GET /v1/auth/rauthy/login` — generates PKCE + `state`/`nonce` in Valkey, `302` to Rauthy `/authorize`.
 * - `GET /v1/auth/rauthy/callback` — consumes `state` atomically (`GETDEL`), exchanges code internally
 *   over Docker, verifies JWT + `nonce`, and `302` redirects with single-use `handoff_code` (no tokens in URL).
 * - `POST /v1/auth/rauthy/exchange` — consumes `handoff_code` atomically and returns session tokens.
 * - `POST /v1/auth/rauthy/refresh` — refreshes session internally against Rauthy.
 * - `POST /v1/auth/rauthy/logout` — revokes refresh token against Rauthy.
 */
fun Route.rauthyAuthRoutes(rauthyOidcAuthService: RauthyOidcAuthService) {
    route("/v1/auth/rauthy") {
        rateLimit(RateLimitNames.AUTH_STRICT) {
            get("/login") {
                val returnTo = call.request.queryParameters["return_to"]
                val redirectUrl = rauthyOidcAuthService.buildLoginRedirectUrl(returnTo)
                call.respondRedirect(url = redirectUrl, permanent = false)
            }

            get("/register") {
                val redirectUrl = rauthyOidcAuthService.buildRegisterRedirectUrl()
                call.respondRedirect(url = redirectUrl, permanent = false)
            }

            get("/callback") {
                val code = call.request.queryParameters["code"].orEmpty()
                val state = call.request.queryParameters["state"].orEmpty()
                val result = rauthyOidcAuthService.handleCallback(code = code, state = state)
                call.respondRedirect(url = result.redirectUrl, permanent = false)
            }

            post("/exchange") {
                val request = call.receive<OidcExchangeRequest>()
                val session = rauthyOidcAuthService.exchangeHandoffCode(request.handoffCode)
                call.respond(HttpStatusCode.OK, session)
            }

            post("/refresh") {
                val request = call.receive<OidcRefreshRequest>()
                val session = rauthyOidcAuthService.refreshSession(request.refreshToken)
                call.respond(HttpStatusCode.OK, session)
            }

            post("/logout") {
                val request = runCatching { call.receive<OidcRefreshRequest?>() }.getOrNull()
                val result = rauthyOidcAuthService.logout(request?.refreshToken)
                call.respond(HttpStatusCode.OK, result)
            }
        }
    }
}
