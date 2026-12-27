package com.miscompras.backend.plugins

import com.miscompras.backend.contracts.common.ClockProvider
import com.miscompras.backend.contracts.config.JwtMode
import com.miscompras.backend.contracts.security.AuthProviderManager
import com.miscompras.backend.contracts.security.AuthenticatedPrincipalPayload
import com.miscompras.backend.infrastructure.security.JwtVerifierProvider
import com.miscompras.backend.infrastructure.security.extractHmacPrincipalPayload
import com.miscompras.backend.infrastructure.security.extractJwksPrincipalPayload
import com.miscompras.backend.infrastructure.security.isExpiredAnonymousBearerToken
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
import io.ktor.util.AttributeKey

const val AUTH_JWT = "auth-jwt"
internal val AuthChallengeHandledKey = AttributeKey<Boolean>("AuthChallengeHandled")

/**
 * Authenticated Ktor principal extracted from a verified access JWT.
 */
data class AuthenticatedUserPrincipal(
    val userId: String,
    val tokenId: String,
    val accountState: String? = null,
) {
    val subject: String
        get() = userId
}

fun Application.configureSecurity(
    jwtVerifierProvider: JwtVerifierProvider,
    authProviderManager: AuthProviderManager? = null,
    clockProvider: ClockProvider? = null,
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
                        accountState = it.accountState,
                    )
                }
            }
            challenge { _, _ ->
                val nowSeconds = (clockProvider?.nowEpochMillis() ?: System.currentTimeMillis()) / 1_000L
                val expiredAnonymous =
                    isExpiredAnonymousBearerToken(
                        rawAuthorizationHeader = call.request.headers[ApiHeaders.AUTHORIZATION],
                        nowEpochSeconds = nowSeconds,
                    )
                val code =
                    if (expiredAnonymous) {
                        AuthenticatedPrincipalPayload.ERROR_CODE_ANONYMOUS_SESSION_EXPIRED
                    } else {
                        StandardErrorCodes.UNAUTHORIZED
                    }
                val message =
                    if (expiredAnonymous) {
                        "Anonymous session has expired."
                    } else {
                        "Missing, expired, or invalid JWT token."
                    }
                call.attributes.put(AuthChallengeHandledKey, true)
                call.respond(
                    status = HttpStatusCode.Unauthorized,
                    message =
                        StandardErrorResponse(
                            code = code,
                            category = ErrorCategory.AUTH,
                            message = message,
                            requestId = call.callId,
                        ),
                )
            }
        }
    }
}
