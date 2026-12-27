package com.miscompras.backend.plugins

import com.miscompras.core.contracts.ApiHeaders
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.plugins.callid.CallId
import io.ktor.server.plugins.callid.callIdMdc
import io.ktor.server.plugins.calllogging.CallLogging
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import org.slf4j.event.Level
import java.util.UUID

const val REQUEST_ID_HEADER = ApiHeaders.REQUEST_ID
private const val MDC_REQUEST_ID_KEY = "requestId"

fun Application.configureLogging() {
    install(CallId) {
        header(REQUEST_ID_HEADER)
        generate { UUID.randomUUID().toString() }
        verify { callId -> callId.isNotBlank() && callId.length <= 128 }
        replyToHeader(REQUEST_ID_HEADER)
    }

    install(CallLogging) {
        level = Level.INFO
        callIdMdc(MDC_REQUEST_ID_KEY)
        filter { call ->
            val path = call.request.path()
            !path.startsWith("/health/")
        }
        format { call ->
            val status = call.response.status()?.value ?: 0
            val method = call.request.httpMethod.value
            val path = call.request.path()
            // Zero-Knowledge / Security boundary: never log Authorization, Cookie, X-Client-Attestation,
            // query parameters, tokens, or request/response payloads (especially on /v1/auth/*).
            if (path.startsWith("/v1/auth/")) {
                "$method $path [redacted-auth] -> $status"
            } else {
                "$method $path -> $status"
            }
        }
    }
}
