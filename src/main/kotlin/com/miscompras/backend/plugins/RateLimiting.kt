package com.miscompras.backend.plugins

import com.miscompras.backend.contracts.config.RateLimitConfig
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.plugins.defaultheaders.DefaultHeaders
import io.ktor.server.plugins.forwardedheaders.ForwardedHeaders
import io.ktor.server.plugins.forwardedheaders.XForwardedHeaders
import io.ktor.server.plugins.ratelimit.RateLimit
import io.ktor.server.plugins.ratelimit.RateLimitName
import kotlin.time.Duration.Companion.minutes

object RateLimitBuckets {
    val DEFAULT = RateLimitName("default")
    val AUTH = RateLimitName("auth")
    val MUTATIONS = RateLimitName("mutations")
}

fun Application.configureRateLimiting(rateLimitConfig: RateLimitConfig) {
    install(ForwardedHeaders)
    install(XForwardedHeaders)
    install(DefaultHeaders) {
        header("X-Content-Type-Options", "nosniff")
        header("X-Frame-Options", "DENY")
        header("Referrer-Policy", "no-referrer")
    }

    install(RateLimit) {
        register(RateLimitBuckets.DEFAULT) {
            rateLimiter(limit = rateLimitConfig.defaultRequestsPerMinute, refillPeriod = 1.minutes)
        }
        register(RateLimitBuckets.AUTH) {
            rateLimiter(limit = rateLimitConfig.authRequestsPerMinute, refillPeriod = 1.minutes)
        }
        register(RateLimitBuckets.MUTATIONS) {
            rateLimiter(limit = rateLimitConfig.mutationsRequestsPerMinute, refillPeriod = 1.minutes)
        }
    }
}
