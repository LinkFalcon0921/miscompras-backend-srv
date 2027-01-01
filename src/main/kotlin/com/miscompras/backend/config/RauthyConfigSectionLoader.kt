package com.miscompras.backend.config

import com.miscompras.backend.contracts.config.AppEnvironment
import com.miscompras.backend.contracts.config.ConfigSource
import com.miscompras.backend.contracts.config.ConfigValidationException
import com.miscompras.backend.contracts.config.FeatureFlagKeys
import com.miscompras.backend.contracts.config.RauthyOidcConfig
import com.miscompras.backend.contracts.security.AuthProviderKind

/**
 * Fail-fast loader for [RauthyOidcConfig] (`0.8.4`), intentionally isolated from
 * `ConfigContracts.kt` (which is near the 600-line cap).
 *
 * When `SERVER_FEATURE_AUTH_RAUTHY_ENABLED=true` or when `AUTH_PROVIDER=rauthy_jwks` with
 * `RAUTHY_*` variables configured, validates internal vs public URLs strictly:
 * - `RAUTHY_PUBLIC_BASE_URL` and `JWT_ISSUER` MUST use `https://` in `staging`/`production`.
 * - `RAUTHY_INTERNAL_BASE_URL` allows `http://` only when `JWT_JWKS_ALLOW_INSECURE_INTERNAL=true`
 *   (or outside `staging`/`production`).
 *
 * TODO(architecture/GEMINI.md §1.2): Kept as a stateless `object` for consistency with existing
 * `*ConfigSectionLoader` objects (e.g. `SecurityConfigSectionLoader`). Plan a dedicated refactor
 * to migrate all config section loaders behind interfaces + `Default*` implementations wired via Koin.
 */
object RauthyConfigSectionLoader {
    fun load(configSource: ConfigSource): RauthyOidcConfig {
        val ctx = ConfigParsingContext(source = configSource)
        val config = load(ctx)
        if (ctx.errors.isNotEmpty()) {
            throw ConfigValidationException(ctx.errors)
        }
        return config
    }

    internal fun load(ctx: ConfigParsingContext): RauthyOidcConfig {
        val envRaw = ctx.get("app.env", "APP_ENV")?.trim().orEmpty()
        val environment = runCatching { AppEnvironment.fromString(envRaw) }.getOrNull()
        val isProdLike = environment == AppEnvironment.STAGING || environment == AppEnvironment.PRODUCTION

        val allowInsecureInternal =
            ctx.parseStrictBoolean(
                propertyKey = "jwt.jwksAllowInsecureInternal",
                envKey = "JWT_JWKS_ALLOW_INSECURE_INTERNAL",
                default = false,
            )
        val authProviderRaw = ctx.get("auth.provider", "AUTH_PROVIDER")?.trim()?.lowercase()
        val jwtModeRaw = ctx.get("jwt.mode", "JWT_MODE")?.trim()?.lowercase()
        val isRauthyAuthProvider =
            authProviderRaw == AuthProviderKind.RAUTHY_JWKS.wireName ||
                (authProviderRaw == null && jwtModeRaw == "jwks")

        val flagEnabled =
            ctx.parseStrictBoolean(
                propertyKey = FeatureFlagKeys.AUTH_RAUTHY_OIDC_ENABLED.propertyKey,
                envKey = FeatureFlagKeys.AUTH_RAUTHY_OIDC_ENABLED.envKey,
                default = FeatureFlagKeys.AUTH_RAUTHY_OIDC_ENABLED.defaultEnabled,
            )
        val internalBaseUrl =
            ctx.get("rauthy.internalBaseUrl", "RAUTHY_INTERNAL_BASE_URL")?.trim().orEmpty()
        val publicBaseUrl =
            ctx.get("rauthy.publicBaseUrl", "RAUTHY_PUBLIC_BASE_URL")?.trim().orEmpty()
        val clientId =
            ctx.get("rauthy.clientId", "RAUTHY_CLIENT_ID")?.trim().orEmpty()
        val clientSecret =
            ctx.get("rauthy.clientSecret", "RAUTHY_CLIENT_SECRET")?.trim().orEmpty()
        val redirectUri =
            ctx.get("rauthy.redirectUri", "RAUTHY_REDIRECT_URI")?.trim().orEmpty()
        val scopes =
            ctx.get("rauthy.scopes", "RAUTHY_SCOPES")?.trim()?.takeIf { it.isNotEmpty() }
                ?: RauthyOidcConfig.DEFAULT_SCOPES
        val allowedReturnUris =
            (ctx.get("rauthy.allowedReturnUris", "RAUTHY_ALLOWED_RETURN_URIS") ?: "")
                .split(",")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
        val stateTtlSeconds =
            ctx.parseLong(
                propertyKey = "rauthy.stateTtlSeconds",
                envKey = "RAUTHY_STATE_TTL_SECONDS",
                default = RauthyOidcConfig.DEFAULT_STATE_TTL_SECONDS,
                min = RauthyOidcConfig.MIN_STATE_TTL_SECONDS,
            )
        val handoffTtlSeconds =
            ctx.parseLong(
                propertyKey = "rauthy.handoffTtlSeconds",
                envKey = "RAUTHY_HANDOFF_TTL_SECONDS",
                default = RauthyOidcConfig.DEFAULT_HANDOFF_TTL_SECONDS,
                min = RauthyOidcConfig.MIN_HANDOFF_TTL_SECONDS,
            )
        val connectTimeoutMs =
            ctx.parseLong(
                propertyKey = "rauthy.httpConnectTimeoutMs",
                envKey = "RAUTHY_HTTP_CONNECT_TIMEOUT_MS",
                default = RauthyOidcConfig.DEFAULT_CONNECT_TIMEOUT_MS,
                min = 1L,
            )
        val requestTimeoutMs =
            ctx.parseLong(
                propertyKey = "rauthy.httpRequestTimeoutMs",
                envKey = "RAUTHY_HTTP_REQUEST_TIMEOUT_MS",
                default = RauthyOidcConfig.DEFAULT_REQUEST_TIMEOUT_MS,
                min = 1L,
            )

        if (stateTtlSeconds > RauthyOidcConfig.MAX_STATE_TTL_SECONDS) {
            ctx.errors +=
                "Invalid RAUTHY_STATE_TTL_SECONDS='$stateTtlSeconds'. " +
                "Must be in ${RauthyOidcConfig.MIN_STATE_TTL_SECONDS}..${RauthyOidcConfig.MAX_STATE_TTL_SECONDS}."
        }
        if (handoffTtlSeconds > RauthyOidcConfig.MAX_HANDOFF_TTL_SECONDS) {
            ctx.errors +=
                "Invalid RAUTHY_HANDOFF_TTL_SECONDS='$handoffTtlSeconds'. " +
                "Must be in ${RauthyOidcConfig.MIN_HANDOFF_TTL_SECONDS}..${RauthyOidcConfig.MAX_HANDOFF_TTL_SECONDS}."
        }

        val rauthyEnvPresent =
            internalBaseUrl.isNotEmpty() &&
                publicBaseUrl.isNotEmpty() &&
                clientId.isNotEmpty() &&
                redirectUri.isNotEmpty()
        val configEnabled = flagEnabled || (isRauthyAuthProvider && rauthyEnvPresent)

        if (configEnabled) {
            if (internalBaseUrl.isEmpty()) {
                ctx.errors +=
                    "Missing required configuration: RAUTHY_INTERNAL_BASE_URL when ${FeatureFlagKeys.AUTH_RAUTHY_OIDC_ENABLED.envKey}=true."
            } else {
                ctx.validateHttpUrl(internalBaseUrl, "RAUTHY_INTERNAL_BASE_URL")
                if (isProdLike && !allowInsecureInternal && !internalBaseUrl.startsWith("https://", ignoreCase = true)) {
                    ctx.errors +=
                        "RAUTHY_INTERNAL_BASE_URL must use https:// in staging/production unless JWT_JWKS_ALLOW_INSECURE_INTERNAL=true."
                }
            }
            if (publicBaseUrl.isEmpty()) {
                ctx.errors +=
                    "Missing required configuration: RAUTHY_PUBLIC_BASE_URL when ${FeatureFlagKeys.AUTH_RAUTHY_OIDC_ENABLED.envKey}=true."
            } else {
                ctx.validateHttpUrl(publicBaseUrl, "RAUTHY_PUBLIC_BASE_URL")
                if (isProdLike && !publicBaseUrl.startsWith("https://", ignoreCase = true)) {
                    ctx.errors += "RAUTHY_PUBLIC_BASE_URL must use https:// in staging and production."
                }
            }
            if (clientId.isEmpty()) {
                ctx.errors +=
                    "Missing required configuration: RAUTHY_CLIENT_ID when ${FeatureFlagKeys.AUTH_RAUTHY_OIDC_ENABLED.envKey}=true."
            }
            if (redirectUri.isEmpty()) {
                ctx.errors +=
                    "Missing required configuration: RAUTHY_REDIRECT_URI when ${FeatureFlagKeys.AUTH_RAUTHY_OIDC_ENABLED.envKey}=true."
            } else {
                ctx.validateHttpUrl(redirectUri, "RAUTHY_REDIRECT_URI")
            }
        }

        return if (ctx.errors.isEmpty()) {
            RauthyOidcConfig(
                enabled = configEnabled,
                internalBaseUrl = internalBaseUrl,
                publicBaseUrl = publicBaseUrl,
                clientId = clientId,
                clientSecret = clientSecret,
                redirectUri = redirectUri,
                scopes = scopes,
                allowedReturnUris = allowedReturnUris,
                stateTtlSeconds = stateTtlSeconds,
                handoffTtlSeconds = handoffTtlSeconds,
                allowInsecureInternalJwks = allowInsecureInternal,
                httpConnectTimeoutMs = connectTimeoutMs,
                httpRequestTimeoutMs = requestTimeoutMs,
            )
        } else {
            RauthyOidcConfig(enabled = false, allowInsecureInternalJwks = allowInsecureInternal)
        }
    }
}
