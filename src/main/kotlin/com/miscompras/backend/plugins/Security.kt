package com.miscompras.backend.plugins

import com.miscompras.backend.security.JwtVerifierProvider
import com.miscompras.core.contracts.ApiErrorCode
import com.miscompras.core.contracts.ApiErrorResponse
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.jwt.JWTPrincipal
import io.ktor.server.auth.jwt.jwt
import io.ktor.server.plugins.callid.callId
import io.ktor.server.response.respond

const val AUTH_JWT = "auth-jwt"

fun Application.configureSecurity(jwtVerifierProvider: JwtVerifierProvider) {
    install(Authentication) {
        jwt(AUTH_JWT) {
            realm = jwtVerifierProvider.realm
            verifier(jwtVerifierProvider.verifier())
            validate { credential ->
                val subject = credential.payload.subject
                if (!subject.isNullOrBlank()) {
                    JWTPrincipal(credential.payload)
                } else {
                    null
                }
            }
            challenge { _, _ ->
                call.respond(
                    status = HttpStatusCode.Unauthorized,
                    message =
                        ApiErrorResponse(
                            errorCode = ApiErrorCode.UNAUTHORIZED,
                            message = "Missing, expired, or invalid JWT token.",
                            retryable = false,
                            details = call.callId?.let { mapOf("requestId" to it) }.orEmpty(),
                        ),
                )
            }
        }
    }
}
