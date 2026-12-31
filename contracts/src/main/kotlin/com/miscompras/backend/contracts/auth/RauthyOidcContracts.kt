package com.miscompras.backend.contracts.auth

import com.miscompras.backend.contracts.common.SafeObjectLogFormatter
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Pending PKCE / OIDC authorization state persisted in Valkey keyed by `SHA-256(state)`.
 */
@Serializable
data class OidcPendingState(
    val nonce: String,
    val codeVerifier: String,
    val redirectUri: String,
    val returnTo: String? = null,
    val createdAtEpochMs: Long,
) {
    override fun toString(): String =
        SafeObjectLogFormatter.format(
            "OidcPendingState",
            "nonce" to nonce,
            "codeVerifier" to codeVerifier,
            "redirectUri" to redirectUri,
            "returnTo" to returnTo,
            "createdAtEpochMs" to createdAtEpochMs,
        )
}

/**
 * Short-lived single-use handoff payload stored in Valkey keyed by `SHA-256(handoff_code)`.
 * Tokens are never placed in redirect URLs; clients exchange `handoff_code` via `POST /v1/auth/rauthy/exchange`.
 */
@Serializable
data class OidcHandoffPayload(
    @SerialName("access_token")
    val accessToken: String,
    @SerialName("refresh_token")
    val refreshToken: String? = null,
    @SerialName("expires_in")
    val expiresIn: Long,
    @SerialName("token_type")
    val tokenType: String = "Bearer",
    @SerialName("user_id")
    val userId: String,
) {
    override fun toString(): String =
        SafeObjectLogFormatter.format(
            "OidcHandoffPayload",
            "accessToken" to accessToken,
            "refreshToken" to refreshToken,
            "expiresIn" to expiresIn,
            "tokenType" to tokenType,
            "userId" to userId,
        )
}

/**
 * Raw token response returned internally by Rauthy's `/auth/v1/oidc/token` endpoint.
 */
@Serializable
data class OidcTokenResponse(
    @SerialName("access_token")
    val accessToken: String,
    @SerialName("id_token")
    val idToken: String? = null,
    @SerialName("refresh_token")
    val refreshToken: String? = null,
    @SerialName("expires_in")
    val expiresIn: Long = 3600L,
    @SerialName("token_type")
    val tokenType: String = "Bearer",
) {
    override fun toString(): String =
        SafeObjectLogFormatter.format(
            "OidcTokenResponse",
            "accessToken" to accessToken,
            "idToken" to idToken,
            "refreshToken" to refreshToken,
            "expiresIn" to expiresIn,
            "tokenType" to tokenType,
        )
}

/**
 * Request body for `POST /v1/auth/rauthy/exchange`.
 */
@Serializable
data class OidcExchangeRequest(
    @SerialName("code")
    val handoffCode: String,
) {
    override fun toString(): String =
        SafeObjectLogFormatter.format(
            "OidcExchangeRequest",
            "handoffCode" to handoffCode,
        )
}

/**
 * Request body for `POST /v1/auth/rauthy/refresh`.
 */
@Serializable
data class OidcRefreshRequest(
    @SerialName("refresh_token")
    val refreshToken: String,
) {
    override fun toString(): String =
        SafeObjectLogFormatter.format(
            "OidcRefreshRequest",
            "refreshToken" to refreshToken,
        )
}

/**
 * Response body returned by `POST /v1/auth/rauthy/exchange` and `POST /v1/auth/rauthy/refresh`.
 */
@Serializable
data class OidcSessionResponse(
    @SerialName("access_token")
    val accessToken: String,
    @SerialName("refresh_token")
    val refreshToken: String? = null,
    @SerialName("expires_in")
    val expiresIn: Long,
    @SerialName("token_type")
    val tokenType: String = "Bearer",
    @SerialName("user_id")
    val userId: String,
    @SerialName("account_state")
    val accountState: String = "authenticated",
) {
    override fun toString(): String =
        SafeObjectLogFormatter.format(
            "OidcSessionResponse",
            "accessToken" to accessToken,
            "refreshToken" to refreshToken,
            "expiresIn" to expiresIn,
            "tokenType" to tokenType,
            "userId" to userId,
            "accountState" to accountState,
        )
}

/**
 * Cryptographic PKCE (`S256`) and opaque token generator port.
 */
interface PkceProvider {
    fun generateOpaqueValue(byteLength: Int = DEFAULT_TOKEN_BYTES): String

    fun generateCodeChallengeS256(codeVerifier: String): String

    companion object {
        const val DEFAULT_TOKEN_BYTES: Int = 32
        const val CODE_VERIFIER_BYTES: Int = 48
    }
}

/**
 * Single-use atomic store for PKCE `state` and `handoff_code` payloads (backed by Valkey `GETDEL`).
 */
interface OidcStateStore {
    suspend fun saveState(
        rawState: String,
        pending: OidcPendingState,
        ttlSeconds: Long,
    )

    suspend fun consumeState(rawState: String): OidcPendingState?

    suspend fun saveHandoff(
        rawHandoffCode: String,
        payload: OidcHandoffPayload,
        ttlSeconds: Long,
    )

    suspend fun consumeHandoff(rawHandoffCode: String): OidcHandoffPayload?
}

/**
 * Internal server-to-server HTTP client port communicating with Rauthy inside Docker.
 */
interface OidcAuthClient : AutoCloseable {
    suspend fun exchangeAuthorizationCode(
        code: String,
        codeVerifier: String,
        redirectUri: String,
    ): OidcTokenResponse

    suspend fun refreshToken(refreshToken: String): OidcTokenResponse

    suspend fun revokeRefreshToken(refreshToken: String)
}

/**
 * Result of `GET /v1/auth/rauthy/callback` directing Ktor to emit a `302` redirect with
 * a short-lived single-use `handoff_code` (never tokens in URL).
 */
data class OidcCallbackRedirect(
    val redirectUrl: String,
)

/**
 * Application service orchestrating Rauthy OIDC Authorization Code + PKCE + `handoff_code` flow.
 */
interface RauthyOidcAuthService {
    suspend fun buildLoginRedirectUrl(returnTo: String?): String

    suspend fun buildRegisterRedirectUrl(): String

    suspend fun handleCallback(
        code: String,
        state: String,
    ): OidcCallbackRedirect

    suspend fun exchangeHandoffCode(handoffCode: String): OidcSessionResponse

    suspend fun refreshSession(refreshToken: String): OidcSessionResponse

    suspend fun logout(refreshToken: String?): AuthLogoutResponse
}
