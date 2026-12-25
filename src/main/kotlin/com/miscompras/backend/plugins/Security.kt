package com.miscompras.backend.plugins

import com.miscompras.backend.contracts.common.AppError
import com.miscompras.backend.contracts.security.AuthenticatedPrincipalPayload
import com.miscompras.backend.infrastructure.security.DefaultJwtTokenService
import com.miscompras.backend.infrastructure.security.JwtVerifierProvider
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.jwt.jwt
import io.ktor.server.plugins.callid.callId
import io.ktor.server.response.respond

const val AUTH_JWT = "auth-jwt"

/**
 * Authenticated Ktor principal extracted from a verified access JWT.
 */
data class AuthenticatedUserPrincipal(
    val userId: String,
    val tokenId: String,
) {
    val subject: String
        get() = userId
}

fun Application.configureSecurity(jwtVerifierProvider: JwtVerifierProvider) {
    install(Authentication) {
        jwt(AUTH_JWT) {
            realm = jwtVerifierProvider.realm
            verifier(jwtVerifierProvider.verifier())
            validate { credential ->
                val payload = credential.payload
                val subject = payload.subject?.takeIf { it.isNotBlank() }
                val tokenId = payload.id?.takeIf { it.isNotBlank() }
                val tokenType = payload.getClaim(DefaultJwtTokenService.CLAIM_TOKEN_TYPE)?.asString()
                val hasValidAudience = payload.audience?.contains(jwtVerifierProvider.audience) == true

                if (
                    subject != null &&
                    tokenId != null &&
                    tokenType == AuthenticatedPrincipalPayload.TOKEN_TYPE_ACCESS &&
                    hasValidAudience
                ) {
                    AuthenticatedUserPrincipal(
                        userId = subject,
                        tokenId = tokenId,
                    )
                } else {
                    null
                }
            }
            challenge { _, _ ->
                val error =
                    AppError.Unauthorized(
                        message = "Missing, expired, or invalid JWT token.",
                    )
                call.respond(
                    status = HttpStatusCode.fromValue(error.httpStatus),
                    message = error.toApiErrorResponse(requestId = call.callId),
                )
            }
        }
    }
}
