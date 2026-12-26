package com.miscompras.backend.plugins

import com.miscompras.backend.contracts.config.AppEnvironment
import com.miscompras.backend.contracts.config.CorsConfig
import com.miscompras.core.contracts.ApiHeaders
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.plugins.cors.routing.CORS
import io.ktor.server.plugins.defaultheaders.DefaultHeaders
import io.ktor.server.plugins.forwardedheaders.ForwardedHeaders
import io.ktor.server.plugins.forwardedheaders.XForwardedHeaders
import java.net.URI

const val IDEMPOTENCY_KEY_HEADER = ApiHeaders.IDEMPOTENCY_KEY
const val CLIENT_ATTESTATION_HEADER = ApiHeaders.CLIENT_ATTESTATION

/**
 * Installs HTTP transport security plugins in strict order:
 * 1. `ForwardedHeaders` / `XForwardedHeaders` (when trusted behind Traefik/Dokploy)
 * 2. `DefaultHeaders` (defensive browser/proxy security headers)
 * 3. `CORS` (explicit configured origins only; never `anyHost()` in production)
 */
fun Application.configureHttpSecurity(
    environment: AppEnvironment,
    corsConfig: CorsConfig,
    trustForwardedHeaders: Boolean = corsConfig.trustForwardedHeaders,
) {
    if (trustForwardedHeaders) {
        install(ForwardedHeaders)
        install(XForwardedHeaders)
    }

    install(DefaultHeaders) {
        header("X-Content-Type-Options", "nosniff")
        header("X-Frame-Options", "DENY")
        header("Referrer-Policy", "no-referrer")
        header("Permissions-Policy", "geolocation=(), microphone=(), camera=()")
        header(HttpHeaders.CacheControl, "no-store")
    }

    install(CORS) {
        corsConfig.allowedOrigins
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .forEach { rawOrigin ->
                if (rawOrigin == "*") {
                    check(environment != AppEnvironment.PRODUCTION) {
                        "Wildcard CORS origin '*' is strictly forbidden in production."
                    }
                    return@forEach
                }
                val uri = URI.create(rawOrigin)
                val host =
                    requireNotNull(uri.host?.takeIf { it.isNotBlank() }) {
                        "Invalid CORS origin '$rawOrigin': host is missing."
                    }
                val hostWithPort =
                    if (uri.port != -1) {
                        "$host:${uri.port}"
                    } else {
                        host
                    }
                val schemes = listOfNotNull(uri.scheme).ifEmpty { listOf("https") }
                allowHost(host = hostWithPort, schemes = schemes)
            }

        allowMethod(HttpMethod.Get)
        allowMethod(HttpMethod.Post)
        allowMethod(HttpMethod.Put)
        allowMethod(HttpMethod.Patch)
        allowMethod(HttpMethod.Delete)
        allowMethod(HttpMethod.Options)

        allowHeader(HttpHeaders.Authorization)
        allowHeader(HttpHeaders.ContentType)
        allowHeader(REQUEST_ID_HEADER)
        allowHeader(IDEMPOTENCY_KEY_HEADER)
        allowHeader(CLIENT_ATTESTATION_HEADER)

        exposeHeader(REQUEST_ID_HEADER)
        exposeHeader(ApiHeaders.RETRY_AFTER)
        exposeHeader(ApiHeaders.IDEMPOTENCY_REPLAYED)
        allowCredentials = true
    }
}
