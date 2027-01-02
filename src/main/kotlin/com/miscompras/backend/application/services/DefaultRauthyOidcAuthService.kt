package com.miscompras.backend.application.services

import com.auth0.jwt.JWT
import com.miscompras.backend.contracts.auth.AuthLogoutResponse
import com.miscompras.backend.contracts.auth.OidcAuthClient
import com.miscompras.backend.contracts.auth.OidcCallbackRedirect
import com.miscompras.backend.contracts.auth.OidcHandoffPayload
import com.miscompras.backend.contracts.auth.OidcPendingState
import com.miscompras.backend.contracts.auth.OidcSessionResponse
import com.miscompras.backend.contracts.auth.OidcStateStore
import com.miscompras.backend.contracts.auth.PkceProvider
import com.miscompras.backend.contracts.auth.RauthyOidcAuthService
import com.miscompras.backend.contracts.common.AppError
import com.miscompras.backend.contracts.common.BackendDomainException
import com.miscompras.backend.contracts.common.ClockProvider
import com.miscompras.backend.contracts.common.InfrastructureError
import com.miscompras.backend.contracts.config.RauthyOidcConfig
import com.miscompras.backend.contracts.security.AuthProviderManager
import com.miscompras.backend.contracts.security.TokenVerificationResult
import io.ktor.http.Url
import io.ktor.http.encodeURLParameter
import org.slf4j.LoggerFactory
import java.security.MessageDigest

/**
 * Orchestrates Rauthy OIDC Authorization Code + PKCE (`S256`) using Valkey atomic `getAndDelete`
 * for both `state` and single-use `handoff_code` exchange (`0.8.4`).
 */
class DefaultRauthyOidcAuthService(
    private val config: RauthyOidcConfig,
    private val stateStore: OidcStateStore,
    private val oidcClient: OidcAuthClient,
    private val authProviderManager: AuthProviderManager,
    private val clockProvider: ClockProvider,
    private val isRauthyOidcEnabled: () -> Boolean,
    private val pkceProvider: PkceProvider,
) : RauthyOidcAuthService {
    override suspend fun buildLoginRedirectUrl(returnTo: String?): String {
        ensureEnabled()
        val validatedReturnTo = validateReturnToOrNull(returnTo)
        val state = pkceProvider.generateOpaqueValue()
        val nonce = pkceProvider.generateOpaqueValue()
        val codeVerifier = pkceProvider.generateOpaqueValue(PkceProvider.CODE_VERIFIER_BYTES)
        val codeChallenge = pkceProvider.generateCodeChallengeS256(codeVerifier)

        stateStore.saveState(
            rawState = state,
            pending =
                OidcPendingState(
                    nonce = nonce,
                    codeVerifier = codeVerifier,
                    redirectUri = config.redirectUri,
                    returnTo = validatedReturnTo,
                    createdAtEpochMs = clockProvider.nowEpochMillis(),
                ),
            ttlSeconds = config.stateTtlSeconds,
        )

        logger.info(
            "OIDC login redirect issued [ttlSeconds={}, redirectUriHost={}, hasReturnTo={}, allowedReturnUriMatched={}]",
            config.stateTtlSeconds,
            safeHost(config.redirectUri),
            !returnTo.isNullOrBlank(),
            validatedReturnTo != null,
        )

        val authorizeBase = "${config.normalizedPublicBaseUrl}$AUTHORIZE_PATH"
        return buildString {
            append(authorizeBase)
            append("?response_type=code")
            append("&client_id=").append(config.clientId.encodeURLParameter())
            append("&redirect_uri=").append(config.redirectUri.encodeURLParameter())
            append("&scope=").append(config.scopes.encodeURLParameter())
            append("&state=").append(state.encodeURLParameter())
            append("&nonce=").append(nonce.encodeURLParameter())
            append("&code_challenge=").append(codeChallenge.encodeURLParameter())
            append("&code_challenge_method=S256")
        }
    }

    override suspend fun buildRegisterRedirectUrl(): String {
        ensureEnabled()
        logger.info("OIDC register redirect issued [publicHost={}]", safeHost(config.normalizedPublicBaseUrl))
        return "${config.normalizedPublicBaseUrl}$REGISTER_PATH"
    }

    override suspend fun handleCallback(
        code: String,
        state: String,
    ): OidcCallbackRedirect {
        ensureEnabled()
        val trimmedCode = code.trim()
        val trimmedState = state.trim()
        logger.info(
            "OIDC callback received [hasCode={}, hasState={}]",
            trimmedCode.isNotEmpty(),
            trimmedState.isNotEmpty(),
        )
        if (trimmedCode.isEmpty() || trimmedState.isEmpty()) {
            logger.warn(
                "OIDC callback rejected: missing required parameters [hasCode={}, hasState={}]",
                trimmedCode.isNotEmpty(),
                trimmedState.isNotEmpty(),
            )
            throw BackendDomainException(
                AppError.Unauthorized(message = "Missing OIDC authorization code or state."),
            )
        }

        val pending =
            stateStore.consumeState(trimmedState)
                ?: run {
                    logger.warn("OIDC callback rejected: state invalid, expired, or already used")
                    throw BackendDomainException(
                        AppError.Unauthorized(message = "OIDC state is invalid, expired, or already used."),
                    )
                }

        val tokenResponse =
            oidcClient.exchangeAuthorizationCode(
                code = trimmedCode,
                codeVerifier = pending.codeVerifier,
                redirectUri = pending.redirectUri,
            )

        verifyNonceIfPresent(idToken = tokenResponse.idToken, expectedNonce = pending.nonce)

        val verified = authProviderManager.verifyToken(tokenResponse.accessToken)
        val principal =
            when (verified) {
                is TokenVerificationResult.Valid -> verified.principal
                is TokenVerificationResult.Expired -> {
                    logger.warn("OIDC callback rejected: access token verification failed [reason=expired]")
                    throw BackendDomainException(
                        AppError.Unauthorized(message = "OIDC access token failed verification."),
                    )
                }

                is TokenVerificationResult.Invalid -> {
                    logger.warn("OIDC callback rejected: access token verification failed [reason=invalid]")
                    throw BackendDomainException(
                        AppError.Unauthorized(message = "OIDC access token failed verification."),
                    )
                }
            }

        val handoffCode = pkceProvider.generateOpaqueValue()
        stateStore.saveHandoff(
            rawHandoffCode = handoffCode,
            payload =
                OidcHandoffPayload(
                    accessToken = tokenResponse.accessToken,
                    refreshToken = tokenResponse.refreshToken,
                    expiresIn = tokenResponse.expiresIn,
                    tokenType = tokenResponse.tokenType,
                    userId = principal.userId,
                ),
            ttlSeconds = config.handoffTtlSeconds,
        )

        logger.info(
            "OIDC callback completed: handoff stored [ttlSeconds={}, hasCustomReturnTo={}]",
            config.handoffTtlSeconds,
            pending.returnTo != null,
        )

        val targetBase = pending.returnTo ?: config.allowedReturnUris.firstOrNull() ?: DEFAULT_MOBILE_CALLBACK_URI
        val separator = if (targetBase.contains('?')) '&' else '?'
        return OidcCallbackRedirect(
            redirectUrl = "$targetBase${separator}code=${handoffCode.encodeURLParameter()}",
        )
    }

    override suspend fun exchangeHandoffCode(handoffCode: String): OidcSessionResponse {
        ensureEnabled()
        val trimmed = handoffCode.trim()
        if (trimmed.isEmpty()) {
            logger.warn("OIDC handoff exchange rejected: missing handoff code")
            throw BackendDomainException(
                AppError.Unauthorized(message = "Handoff code is missing or invalid."),
            )
        }
        val payload =
            stateStore.consumeHandoff(trimmed)
                ?: run {
                    logger.warn("OIDC handoff exchange rejected: handoff code invalid, expired, or already used")
                    throw BackendDomainException(
                        AppError.Unauthorized(message = "Handoff code is invalid, expired, or already used."),
                    )
                }
        logger.info("OIDC handoff exchange succeeded [hasRefreshToken={}]", payload.refreshToken != null)
        return OidcSessionResponse(
            accessToken = payload.accessToken,
            refreshToken = payload.refreshToken,
            expiresIn = payload.expiresIn,
            tokenType = payload.tokenType,
            userId = payload.userId,
            accountState = ACCOUNT_STATE_AUTHENTICATED,
        )
    }

    override suspend fun refreshSession(refreshToken: String): OidcSessionResponse {
        ensureEnabled()
        val trimmed = refreshToken.trim()
        if (trimmed.isEmpty()) {
            logger.warn("OIDC session refresh rejected: missing refresh token")
            throw BackendDomainException(
                AppError.Unauthorized(message = "Refresh token is missing or invalid."),
            )
        }
        val tokenResponse = oidcClient.refreshToken(trimmed)
        val verified = authProviderManager.verifyToken(tokenResponse.accessToken)
        val principal =
            when (verified) {
                is TokenVerificationResult.Valid -> verified.principal
                is TokenVerificationResult.Expired -> {
                    logger.warn("OIDC session refresh rejected: refreshed access token verification failed [reason=expired]")
                    throw BackendDomainException(
                        AppError.Unauthorized(message = "Refreshed OIDC access token failed verification."),
                    )
                }

                is TokenVerificationResult.Invalid -> {
                    logger.warn("OIDC session refresh rejected: refreshed access token verification failed [reason=invalid]")
                    throw BackendDomainException(
                        AppError.Unauthorized(message = "Refreshed OIDC access token failed verification."),
                    )
                }
            }
        logger.info("OIDC session refresh succeeded [hasRefreshToken={}]", tokenResponse.refreshToken != null)
        return OidcSessionResponse(
            accessToken = tokenResponse.accessToken,
            refreshToken = tokenResponse.refreshToken,
            expiresIn = tokenResponse.expiresIn,
            tokenType = tokenResponse.tokenType,
            userId = principal.userId,
            accountState = ACCOUNT_STATE_AUTHENTICATED,
        )
    }

    override suspend fun logout(refreshToken: String?): AuthLogoutResponse {
        if (!refreshToken.isNullOrBlank()) {
            oidcClient.revokeRefreshToken(refreshToken.trim())
        }
        return AuthLogoutResponse(revoked = true)
    }

    private fun ensureEnabled() {
        val flagEnabled = isRauthyOidcEnabled()
        val configEnabled = config.enabled
        if (!flagEnabled || !configEnabled) {
            logger.warn(
                "Rauthy OIDC unavailable (503): flagEnabled={}, configEnabled={}",
                flagEnabled,
                configEnabled,
            )
            throw BackendDomainException(
                AppError.Infrastructure(
                    cause =
                        InfrastructureError.Unavailable(
                            component = "rauthy_oidc",
                            message = "Rauthy OIDC authentication is currently disabled.",
                        ),
                ),
            )
        }
    }

    private fun validateReturnToOrNull(rawReturnTo: String?): String? {
        val candidate = rawReturnTo?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val allowed = config.allowedReturnUris
        if (allowed.isEmpty() || allowed.none { prefix -> candidate.startsWith(prefix) }) {
            logger.warn(
                "OIDC login redirect rejected: return_to URI not allowed [allowedCount={}]",
                allowed.size,
            )
            throw BackendDomainException(
                AppError.InvalidPayload(message = "Requested return_to URI is not in RAUTHY_ALLOWED_RETURN_URIS."),
            )
        }
        return candidate
    }

    private fun verifyNonceIfPresent(
        idToken: String?,
        expectedNonce: String,
    ) {
        if (idToken.isNullOrBlank()) {
            logger.warn("OIDC callback rejected: id_token missing")
            throw BackendDomainException(
                AppError.Unauthorized(message = "OIDC response is missing id_token required for nonce verification."),
            )
        }
        val actualNonce =
            runCatching { JWT.decode(idToken).getClaim("nonce")?.asString() }.getOrNull()
                ?: run {
                    logger.warn("OIDC callback rejected: id_token missing nonce claim")
                    throw BackendDomainException(
                        AppError.Unauthorized(message = "OIDC id_token is missing nonce claim."),
                    )
                }
        val matches =
            MessageDigest.isEqual(
                actualNonce.toByteArray(Charsets.UTF_8),
                expectedNonce.toByteArray(Charsets.UTF_8),
            )
        if (!matches) {
            logger.warn("OIDC callback rejected: nonce verification failed")
            throw BackendDomainException(
                AppError.Unauthorized(message = "OIDC nonce verification failed."),
            )
        }
    }

    private fun safeHost(rawUrl: String): String = runCatching { Url(rawUrl).host }.getOrDefault("invalid")

    companion object {
        const val AUTHORIZE_PATH: String = "/auth/v1/oidc/authorize"
        const val REGISTER_PATH: String = "/auth/v1/users/register"
        const val DEFAULT_MOBILE_CALLBACK_URI: String = "miscompras://auth/callback"
        const val ACCOUNT_STATE_AUTHENTICATED: String = "authenticated"
        private val logger = LoggerFactory.getLogger(DefaultRauthyOidcAuthService::class.java)
    }
}
