package com.miscompras.backend.plugins

import com.miscompras.backend.contracts.config.CorsConfig
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.plugins.cors.routing.CORS
import java.net.URI

const val IDEMPOTENCY_KEY_HEADER = "Idempotency-Key"
const val CLIENT_ATTESTATION_HEADER = "X-Client-Attestation"

fun Application.configureCors(corsConfig: CorsConfig) {
    install(CORS) {
        corsConfig.allowedOrigins.forEach { rawOrigin ->
            if (rawOrigin == "*") {
                anyHost()
            } else {
                val uri = URI.create(rawOrigin)
                val hostWithPort =
                    if (uri.port != -1) {
                        "${uri.host}:${uri.port}"
                    } else {
                        uri.host
                    }
                val schemes = listOfNotNull(uri.scheme).ifEmpty { listOf("https") }
                allowHost(host = hostWithPort, schemes = schemes)
            }
        }

        allowMethod(HttpMethod.Get)
        allowMethod(HttpMethod.Post)
        allowMethod(HttpMethod.Put)
        allowMethod(HttpMethod.Patch)
        allowMethod(HttpMethod.Delete)
        allowMethod(HttpMethod.Options)

        allowHeader(HttpHeaders.ContentType)
        allowHeader(HttpHeaders.Authorization)
        allowHeader(IDEMPOTENCY_KEY_HEADER)
        allowHeader(REQUEST_ID_HEADER)
        allowHeader(CLIENT_ATTESTATION_HEADER)

        exposeHeader(REQUEST_ID_HEADER)
        allowCredentials = true
    }
}
