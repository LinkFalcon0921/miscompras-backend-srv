package com.miscompras.backend.plugins

import com.miscompras.backend.contracts.common.AppError
import com.miscompras.backend.contracts.common.BackendDomainException
import com.miscompras.backend.contracts.config.RateLimitConfig
import com.miscompras.backend.contracts.security.DistributedRateLimitStore
import com.miscompras.core.contracts.ApiHeaders
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.createRouteScopedPlugin
import io.ktor.server.auth.AuthenticationChecked
import io.ktor.server.auth.principal
import io.ktor.server.plugins.origin
import io.ktor.server.response.header
import io.ktor.server.routing.Route
import io.ktor.server.routing.RouteSelector
import io.ktor.server.routing.RouteSelectorEvaluation
import io.ktor.server.routing.RoutingResolveContext
import io.ktor.util.AttributeKey

/**
 * Identifier for a distributed rate-limit profile.
 */
data class RateLimitProfile(
    val name: String,
)

/**
 * Reusable stateless rate-limit profile identifiers shared across HTTP route groups.
 */
object RateLimitNames {
    /** Moderate per-IP quota for public bootstrap endpoints (`/v1/bootstrap/config`). */
    val PUBLIC_BOOTSTRAP: RateLimitProfile = RateLimitProfile("public-bootstrap")

    /** Strict per-IP quota reserved for authentication and invite endpoints (Phase 2.3 / 3). */
    val AUTH_STRICT: RateLimitProfile = RateLimitProfile("auth-strict")

    /** Per-user quota keyed by authenticated JWT `userId` with fallback to client IP. */
    val API_AUTHENTICATED: RateLimitProfile = RateLimitProfile("api-authenticated")
}

private data class DistributedRateLimitSettings(
    val config: RateLimitConfig,
    val store: DistributedRateLimitStore,
    val enabled: Boolean,
)

private class RouteRateLimitPluginConfig {
    var profile: RateLimitProfile = RateLimitNames.API_AUTHENTICATED
}

private val DistributedRateLimitSettingsKey =
    AttributeKey<DistributedRateLimitSettings>("DistributedRateLimitSettings")

private object PassThroughRateLimitSelector : RouteSelector() {
    override suspend fun evaluate(
        context: RoutingResolveContext,
        segmentIndex: Int,
    ): RouteSelectorEvaluation = RouteSelectorEvaluation.Transparent
}

private val DistributedRateLimitRoutePlugin =
    createRouteScopedPlugin(
        name = "DistributedRateLimitRoutePlugin",
        createConfiguration = ::RouteRateLimitPluginConfig,
    ) {
        val profile = pluginConfig.profile
        on(AuthenticationChecked) { call ->
            val settings =
                call.application.attributes.getOrNull(DistributedRateLimitSettingsKey)
                    ?: return@on
            if (!settings.enabled) return@on

            val (limit, subject) = resolveQuotaAndSubject(call, profile, settings.config)
            val decision =
                settings.store.checkAndIncrement(
                    bucket = profile.name,
                    subject = subject,
                    limit = limit,
                    windowSeconds = settings.config.refillPeriodSeconds,
                )

            if (!decision.allowed) {
                call.response.header(ApiHeaders.RETRY_AFTER, decision.retryAfterSeconds.toString())
                throw BackendDomainException(
                    AppError.RateLimited(
                        details = mapOf("retryAfterSeconds" to decision.retryAfterSeconds.toString()),
                    ),
                )
            }
        }
    }

fun Application.configureRateLimiting(
    rateLimitConfig: RateLimitConfig,
    rateLimitStore: DistributedRateLimitStore,
    enabled: Boolean = true,
) {
    attributes.put(
        DistributedRateLimitSettingsKey,
        DistributedRateLimitSettings(
            config = rateLimitConfig,
            store = rateLimitStore,
            enabled = enabled,
        ),
    )
}

fun Route.rateLimit(
    name: RateLimitProfile,
    build: Route.() -> Unit,
): Route {
    val scopedRoute = createChild(PassThroughRateLimitSelector)
    scopedRoute.install(DistributedRateLimitRoutePlugin) {
        profile = name
    }
    scopedRoute.build()
    return scopedRoute
}

private fun resolveQuotaAndSubject(
    call: ApplicationCall,
    profile: RateLimitProfile,
    config: RateLimitConfig,
): Pair<Int, String> =
    when (profile) {
        RateLimitNames.PUBLIC_BOOTSTRAP ->
            config.publicBootstrapRequestsPerMinute to "ip:${call.clientIpKey()}"

        RateLimitNames.AUTH_STRICT ->
            config.authRequestsPerMinute to "ip:${call.clientIpKey()}"

        else -> {
            val userId = call.principal<AuthenticatedUserPrincipal>()?.userId
            val subject =
                if (!userId.isNullOrBlank()) {
                    "user:$userId"
                } else {
                    "ip:${call.clientIpKey()}"
                }
            config.defaultRequestsPerMinute to subject
        }
    }

private fun ApplicationCall.clientIpKey(): String = request.origin.remoteAddress.takeIf { it.isNotBlank() } ?: "unknown"
