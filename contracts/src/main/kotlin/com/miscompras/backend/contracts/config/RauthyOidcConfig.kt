package com.miscompras.backend.contracts.config

import com.miscompras.backend.contracts.common.SafeObjectLogFormatter

/**
 * Immutable fail-fast configuration for the Rauthy OIDC / PKCE BFF proxy (`0.8.4`).
 *
 * Keeps `ConfigContracts.kt` below the 600-line cap and redacts [clientSecret] in `toString()`.
 */
data class RauthyOidcConfig(
    val enabled: Boolean = false,
    val internalBaseUrl: String = "",
    val publicBaseUrl: String = "",
    val clientId: String = "",
    val clientSecret: String = "",
    val redirectUri: String = "",
    val scopes: String = DEFAULT_SCOPES,
    val allowedReturnUris: List<String> = emptyList(),
    val stateTtlSeconds: Long = DEFAULT_STATE_TTL_SECONDS,
    val handoffTtlSeconds: Long = DEFAULT_HANDOFF_TTL_SECONDS,
    val allowInsecureInternalJwks: Boolean = false,
    val httpConnectTimeoutMs: Long = DEFAULT_CONNECT_TIMEOUT_MS,
    val httpRequestTimeoutMs: Long = DEFAULT_REQUEST_TIMEOUT_MS,
) {
    init {
        require(stateTtlSeconds in MIN_STATE_TTL_SECONDS..MAX_STATE_TTL_SECONDS) {
            "RauthyOidcConfig.stateTtlSeconds must be in $MIN_STATE_TTL_SECONDS..$MAX_STATE_TTL_SECONDS, got $stateTtlSeconds."
        }
        require(handoffTtlSeconds in MIN_HANDOFF_TTL_SECONDS..MAX_HANDOFF_TTL_SECONDS) {
            "RauthyOidcConfig.handoffTtlSeconds must be in $MIN_HANDOFF_TTL_SECONDS..$MAX_HANDOFF_TTL_SECONDS, got $handoffTtlSeconds."
        }
        require(httpConnectTimeoutMs > 0L) { "RauthyOidcConfig.httpConnectTimeoutMs must be > 0." }
        require(httpRequestTimeoutMs > 0L) { "RauthyOidcConfig.httpRequestTimeoutMs must be > 0." }
        if (enabled) {
            require(internalBaseUrl.isNotBlank()) { "RauthyOidcConfig.internalBaseUrl must not be blank when enabled." }
            require(publicBaseUrl.isNotBlank()) { "RauthyOidcConfig.publicBaseUrl must not be blank when enabled." }
            require(clientId.isNotBlank()) { "RauthyOidcConfig.clientId must not be blank when enabled." }
            require(redirectUri.isNotBlank()) { "RauthyOidcConfig.redirectUri must not be blank when enabled." }
        }
    }

    val normalizedInternalBaseUrl: String
        get() = internalBaseUrl.trim().trimEnd('/')

    val normalizedPublicBaseUrl: String
        get() = publicBaseUrl.trim().trimEnd('/')

    override fun toString(): String =
        SafeObjectLogFormatter.format(
            "RauthyOidcConfig",
            "enabled" to enabled,
            "internalBaseUrl" to internalBaseUrl,
            "publicBaseUrl" to publicBaseUrl,
            "clientId" to clientId,
            "clientSecret" to clientSecret,
            "redirectUri" to redirectUri,
            "scopes" to scopes,
            "stateTtlSeconds" to stateTtlSeconds,
            "handoffTtlSeconds" to handoffTtlSeconds,
            "allowInsecureInternalJwks" to allowInsecureInternalJwks,
        )

    companion object {
        const val DEFAULT_SCOPES: String = "openid profile email"
        const val MIN_STATE_TTL_SECONDS: Long = 60L
        const val MAX_STATE_TTL_SECONDS: Long = 900L
        const val DEFAULT_STATE_TTL_SECONDS: Long = 300L
        const val MIN_HANDOFF_TTL_SECONDS: Long = 15L
        const val MAX_HANDOFF_TTL_SECONDS: Long = 120L
        const val DEFAULT_HANDOFF_TTL_SECONDS: Long = 60L
        const val DEFAULT_CONNECT_TIMEOUT_MS: Long = 2_000L
        const val DEFAULT_REQUEST_TIMEOUT_MS: Long = 5_000L
    }
}
