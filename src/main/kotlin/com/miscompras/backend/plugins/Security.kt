package com.miscompras.backend.plugins

import com.miscompras.backend.contracts.config.JwtMode
import com.miscompras.backend.contracts.security.AuthProviderManager
import com.miscompras.backend.infrastructure.security.JwtVerifierProvider
import com.miscompras.backend.infrastructure.security.extractHmacPrincipalPayload
import com.miscompras.backend.infrastructure.security.extractJwksPrincipalPayload
import com.miscompras.core.contracts.ApiHeaders
import com.miscompras.core.contracts.ErrorCategory
import com.miscompras.core.contracts.StandardErrorCodes
import com.miscompras.core.contracts.StandardErrorResponse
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

fun Application.configureSecurity(
    jwtVerifierProvider: JwtVerifierProvider,
    authProviderManager: AuthProviderManager? = null,
) {
    install(Authentication) {
        jwt(AUTH_JWT) {
            realm = authProviderManager?.activeStrategy?.realm ?: jwtVerifierProvider.realm
            verifier(jwtVerifierProvider.verifier())
            validate { credential ->
                val principal =
                    when (jwtVerifierProvider.mode) {
                        JwtMode.HMAC ->
                            extractHmacPrincipalPayload(
                                payload = credential.payload,
                                expectedAudience = jwtVerifierProvider.audience,
                            )

                        JwtMode.JWKS ->
                            extractJwksPrincipalPayload(
                                payload = credential.payload,
                                expectedAudience = jwtVerifierProvider.audience,
                                rawAuthorizationHeader = request.headers[ApiHeaders.AUTHORIZATION],
                            )
                    }

                principal?.let {
                    AuthenticatedUserPrincipal(
                        userId = it.userId,
                        tokenId = it.tokenId,
                    )
                }
            }
            challenge { _, _ ->
                call.respond(
                    status = HttpStatusCode.Unauthorized,
                    message =
                        StandardErrorResponse(
                            code = StandardErrorCodes.UNAUTHORIZED,
                            category = ErrorCategory.AUTH,
                            message = "Missing, expired, or invalid JWT token.",
                            requestId = call.callId,
                        ),
                )
            }
        }
    }
}
