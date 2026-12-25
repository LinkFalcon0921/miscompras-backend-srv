package com.miscompras.backend.plugins

import com.miscompras.backend.contracts.config.RateLimitConfig
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.auth.principal
import io.ktor.server.plugins.origin
import io.ktor.server.plugins.ratelimit.RateLimit
import io.ktor.server.plugins.ratelimit.RateLimitName
import kotlin.time.Duration.Companion.seconds

/**
 * Reusable stateless rate-limit profile identifiers shared across HTTP route groups.
 */
object RateLimitNames {
    /** Moderate per-IP quota for public bootstrap endpoints (`/v1/bootstrap/config`). */
    val PUBLIC_BOOTSTRAP: RateLimitName = RateLimitName("public-bootstrap")

    /** Strict per-IP quota reserved for authentication and invite endpoints (Phase 2.3 / 3). */
    val AUTH_STRICT: RateLimitName = RateLimitName("auth-strict")

    /** Per-user quota keyed by authenticated JWT `userId` with fallback to client IP. */
    val API_AUTHENTICATED: RateLimitName = RateLimitName("api-authenticated")
}

fun Application.configureRateLimiting(
    rateLimitConfig: RateLimitConfig,
    enabled: Boolean = true,
) {
    val refillPeriod = rateLimitConfig.refillPeriodSeconds.seconds

    install(RateLimit) {
        register(RateLimitNames.PUBLIC_BOOTSTRAP) {
            rateLimiter(
                limit = if (enabled) rateLimitConfig.publicBootstrapRequestsPerMinute else Int.MAX_VALUE,
                refillPeriod = refillPeriod,
            )
            requestKey { call -> "ip:${call.clientIpKey()}" }
        }

        register(RateLimitNames.AUTH_STRICT) {
            rateLimiter(
                limit = if (enabled) rateLimitConfig.authRequestsPerMinute else Int.MAX_VALUE,
                refillPeriod = refillPeriod,
            )
            requestKey { call -> "ip:${call.clientIpKey()}" }
        }

        register(RateLimitNames.API_AUTHENTICATED) {
            rateLimiter(
                limit = if (enabled) rateLimitConfig.defaultRequestsPerMinute else Int.MAX_VALUE,
                refillPeriod = refillPeriod,
            )
            requestKey { call ->
                val userId = call.principal<AuthenticatedUserPrincipal>()?.userId
                if (!userId.isNullOrBlank()) {
                    "user:$userId"
                } else {
                    "ip:${call.clientIpKey()}"
                }
            }
        }
    }
}

private fun ApplicationCall.clientIpKey(): String = request.origin.remoteAddress.takeIf { it.isNotBlank() } ?: "unknown"
