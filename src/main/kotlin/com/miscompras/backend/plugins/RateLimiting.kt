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
 * Closed set of distributed rate-limit profiles (OCP).
 */
enum class RateLimitProfile(
    val wireName: String,
) {
    PUBLIC_BOOTSTRAP("public-bootstrap"),
    AUTH_ANONYMOUS("auth-anonymous"),
    AUTH_STRICT("auth-strict"),
    API_MUTATIONS("api-mutations"),
    API_AUTHENTICATED("api-authenticated"),
}

/**
 * Reusable stateless rate-limit profile identifiers shared across HTTP route groups.
 */
object RateLimitNames {
    /** Moderate per-IP quota for public bootstrap endpoints (`/v1/bootstrap/config`). */
    val PUBLIC_BOOTSTRAP: RateLimitProfile = RateLimitProfile.PUBLIC_BOOTSTRAP

    /** Per-IP quota for anonymous session creation (`POST /v1/auth/anonymous`). */
    val AUTH_ANONYMOUS: RateLimitProfile = RateLimitProfile.AUTH_ANONYMOUS

    /** Strict per-user (or per-IP fallback) quota reserved for authentication and invite redemption endpoints. */
    val AUTH_STRICT: RateLimitProfile = RateLimitProfile.AUTH_STRICT

    /** Per-user quota for mutating REST endpoints (`POST`, `PATCH`, `DELETE`). */
    val API_MUTATIONS: RateLimitProfile = RateLimitProfile.API_MUTATIONS

    /** Per-user quota keyed by authenticated JWT `userId` with fallback to client IP (reads & SSE). */
    val API_AUTHENTICATED: RateLimitProfile = RateLimitProfile.API_AUTHENTICATED
}

private data class DistributedRateLimitSettings(
    val config: RateLimitConfig,
    val store: DistributedRateLimitStore,
    val isEnabled: () -> Boolean,
)

private class RouteRateLimitPluginConfig {
    var profile: RateLimitProfile = RateLimitNames.API_AUTHENTICATED
}

private val DistributedRateLimitSettingsKey =
    AttributeKey<DistributedRateLimitSettings>("DistributedRateLimitSettings")

private class RateLimitRouteSelector(
    private val profile: RateLimitProfile,
) : RouteSelector() {
    override suspend fun evaluate(
        context: RoutingResolveContext,
        segmentIndex: Int,
    ): RouteSelectorEvaluation = RouteSelectorEvaluation.Transparent

    override fun toString(): String = "(rateLimit:${profile.wireName})"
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
            if (!settings.isEnabled()) return@on

            val (limit, subject) = resolveQuotaAndSubject(call, profile, settings.config)
            val decision =
                settings.store.checkAndIncrement(
                    bucket = profile.wireName,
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
    isEnabled: () -> Boolean = { enabled },
) {
    attributes.put(
        DistributedRateLimitSettingsKey,
        DistributedRateLimitSettings(
            config = rateLimitConfig,
            store = rateLimitStore,
            isEnabled = isEnabled,
        ),
    )
}

fun Route.rateLimit(
    name: RateLimitProfile,
    build: Route.() -> Unit,
): Route {
    val scopedRoute = createChild(RateLimitRouteSelector(name))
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

        RateLimitNames.AUTH_ANONYMOUS ->
            config.authRequestsPerMinute to "ip:${call.clientIpKey()}"

        RateLimitNames.AUTH_STRICT ->
            config.authRequestsPerMinute to userOrIpSubject(call)

        RateLimitNames.API_MUTATIONS ->
            config.mutationsRequestsPerMinute to userOrIpSubject(call)

        else ->
            config.defaultRequestsPerMinute to userOrIpSubject(call)
    }

private fun userOrIpSubject(call: ApplicationCall): String {
    val userId = call.principal<AuthenticatedUserPrincipal>()?.userId
    return if (!userId.isNullOrBlank()) {
        "user:$userId"
    } else {
        "ip:${call.clientIpKey()}"
    }
}

private fun ApplicationCall.clientIpKey(): String = request.origin.remoteAddress.takeIf { it.isNotBlank() } ?: "unknown"
