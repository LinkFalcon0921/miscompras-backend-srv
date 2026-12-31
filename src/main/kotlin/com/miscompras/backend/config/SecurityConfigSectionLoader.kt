package com.miscompras.backend.config

import com.miscompras.backend.contracts.config.AnonymousAuthConfig
import com.miscompras.backend.contracts.config.AppEnvironment
import com.miscompras.backend.contracts.config.CorsConfig
import com.miscompras.backend.contracts.config.JwtConfig
import com.miscompras.backend.contracts.config.JwtMode
import com.miscompras.backend.contracts.config.RateLimitConfig
import com.miscompras.backend.contracts.security.AuthProviderKind

internal data class SecurityConfigSection(
    val jwt: JwtConfig?,
    val authProvider: AuthProviderKind?,
    val cors: CorsConfig?,
    val rateLimit: RateLimitConfig,
    val anonymousAuth: AnonymousAuthConfig?,
)

internal object SecurityConfigSectionLoader {
    fun load(
        ctx: ConfigParsingContext,
        environment: AppEnvironment?,
    ): SecurityConfigSection {
        val rawAuthProvider = ctx.get("auth.provider", "AUTH_PROVIDER")?.trim()?.takeIf { it.isNotEmpty() }
        val explicitAuthProvider =
            if (rawAuthProvider != null) {
                runCatching { AuthProviderKind.fromString(rawAuthProvider) }
                    .onFailure { ctx.errors += it.message ?: "Invalid AUTH_PROVIDER" }
                    .getOrNull()
            } else {
                null
            }
        if (explicitAuthProvider == AuthProviderKind.SUPABASE) {
            ctx.errors +=
                "AUTH_PROVIDER='supabase' is reserved for 0.9.0 and is not enabled yet. " +
                "Active providers: ${AuthProviderKind.LOCAL_HMAC.wireName}, ${AuthProviderKind.RAUTHY_JWKS.wireName}."
        }

        val rawJwtMode = ctx.get("jwt.mode", "JWT_MODE")?.trim()?.takeIf { it.isNotEmpty() }
        val inferredJwtModeRaw =
            rawJwtMode
                ?: when (explicitAuthProvider) {
                    AuthProviderKind.RAUTHY_JWKS -> JwtMode.JWKS.value
                    AuthProviderKind.LOCAL_HMAC, AuthProviderKind.SUPABASE, null -> JwtMode.HMAC.value
                }
        val jwtMode =
            runCatching { JwtMode.fromString(inferredJwtModeRaw) }
                .onFailure { ctx.errors += it.message ?: "Invalid JWT_MODE" }
                .getOrNull()

        val resolvedAuthProvider =
            explicitAuthProvider
                ?: when (jwtMode) {
                    JwtMode.HMAC -> AuthProviderKind.LOCAL_HMAC
                    JwtMode.JWKS -> AuthProviderKind.RAUTHY_JWKS
                    null -> null
                }

        if (explicitAuthProvider != null && jwtMode != null && explicitAuthProvider != AuthProviderKind.SUPABASE) {
            val expectedMode =
                when (explicitAuthProvider) {
                    AuthProviderKind.LOCAL_HMAC -> JwtMode.HMAC
                    AuthProviderKind.RAUTHY_JWKS -> JwtMode.JWKS
                    AuthProviderKind.SUPABASE -> jwtMode
                }
            if (jwtMode != expectedMode) {
                ctx.errors +=
                    "Conflicting AUTH_PROVIDER='${explicitAuthProvider.wireName}' and JWT_MODE='${jwtMode.value}'."
            }
        }

        val jwtIssuer = ctx.requireNonBlank("jwt.issuer", "JWT_ISSUER")
        val jwtAudience = ctx.requireNonBlank("jwt.audience", "JWT_AUDIENCE")
        val jwtRealm = ctx.get("jwt.realm", "JWT_REALM") ?: JwtConfig.DEFAULT_REALM
        val jwtExpirationSeconds =
            ctx.parseLong("jwt.expirationSeconds", "JWT_EXPIRATION_SECONDS", default = JwtConfig.DEFAULT_EXPIRATION_SECONDS)
        val jwtLeewaySeconds =
            ctx.parseLong("jwt.leewaySeconds", "JWT_LEEWAY_SECONDS", default = JwtConfig.DEFAULT_LEEWAY_SECONDS, min = 0L)

        val jwtSecret =
            if (jwtMode == JwtMode.HMAC) {
                val secret = ctx.requireNonBlank("jwt.secret", "JWT_SECRET")
                if (secret.isNotEmpty() && secret.encodeToByteArray().size < JwtConfig.MIN_SECRET_BYTES) {
                    ctx.errors += "Invalid JWT_SECRET length: must be at least ${JwtConfig.MIN_SECRET_BYTES} bytes."
                }
                secret
            } else {
                ""
            }

        val allowInsecureInternalJwks =
            ctx.parseStrictBoolean(
                propertyKey = "jwt.jwksAllowInsecureInternal",
                envKey = "JWT_JWKS_ALLOW_INSECURE_INTERNAL",
                default = false,
            )
        val jwksUrl =
            if (jwtMode == JwtMode.JWKS) {
                val url = ctx.requireNonBlank("jwt.jwksUrl", "JWT_JWKS_URL")
                if (url.isNotEmpty()) {
                    ctx.validateHttpUrl(url, "JWT_JWKS_URL")
                    if ((environment == AppEnvironment.STAGING || environment == AppEnvironment.PRODUCTION) &&
                        !allowInsecureInternalJwks &&
                        !url.startsWith("https://", ignoreCase = true)
                    ) {
                        ctx.errors +=
                            "JWT_JWKS_URL must use https:// when APP_ENV is staging or production " +
                            "(set JWT_JWKS_ALLOW_INSECURE_INTERNAL=true for internal Docker HTTP)."
                    }
                    if ((environment == AppEnvironment.STAGING || environment == AppEnvironment.PRODUCTION) &&
                        jwtIssuer.startsWith("http://", ignoreCase = true)
                    ) {
                        ctx.errors += "JWT_ISSUER must use https:// when APP_ENV is staging or production."
                    }
                }
                url
            } else {
                null
            }

        val jwksCacheSize =
            ctx.parseLong("jwt.jwksCacheSize", "JWT_JWKS_CACHE_SIZE", default = JwtConfig.DEFAULT_JWKS_CACHE_SIZE)
        val jwksCacheTtlSeconds =
            ctx.parseLong("jwt.jwksCacheTtlSeconds", "JWT_JWKS_CACHE_TTL_SECONDS", default = JwtConfig.DEFAULT_JWKS_CACHE_TTL_SECONDS)
        val jwksRateLimitBucketSize =
            ctx.parseLong(
                "jwt.jwksRateLimitBucketSize",
                "JWT_JWKS_RATE_LIMIT_BUCKET_SIZE",
                default = JwtConfig.DEFAULT_JWKS_RATE_LIMIT_BUCKET_SIZE,
            )
        val jwksConnectTimeoutMs =
            ctx.parseInt(
                "jwt.jwksConnectTimeoutMs",
                "JWT_JWKS_CONNECT_TIMEOUT_MS",
                default = JwtConfig.DEFAULT_JWKS_CONNECT_TIMEOUT_MS,
            )
        val jwksReadTimeoutMs =
            ctx.parseInt(
                "jwt.jwksReadTimeoutMs",
                "JWT_JWKS_READ_TIMEOUT_MS",
                default = JwtConfig.DEFAULT_JWKS_READ_TIMEOUT_MS,
            )

        val jwtConfig =
            if (jwtMode != null && jwtIssuer.isNotEmpty() && jwtAudience.isNotEmpty()) {
                when (jwtMode) {
                    JwtMode.HMAC ->
                        if (jwtSecret.encodeToByteArray().size >= JwtConfig.MIN_SECRET_BYTES) {
                            JwtConfig(
                                mode = JwtMode.HMAC,
                                secret = jwtSecret,
                                issuer = jwtIssuer,
                                audience = jwtAudience,
                                realm = jwtRealm,
                                expirationSeconds = jwtExpirationSeconds,
                                leewaySeconds = jwtLeewaySeconds,
                            )
                        } else {
                            null
                        }

                    JwtMode.JWKS ->
                        if (!jwksUrl.isNullOrBlank() && ctx.errors.none { it.contains("JWT_JWKS_URL") }) {
                            JwtConfig(
                                mode = JwtMode.JWKS,
                                jwksUrl = jwksUrl,
                                issuer = jwtIssuer,
                                audience = jwtAudience,
                                realm = jwtRealm,
                                expirationSeconds = jwtExpirationSeconds,
                                leewaySeconds = jwtLeewaySeconds,
                                jwksCacheSize = jwksCacheSize,
                                jwksCacheTtlSeconds = jwksCacheTtlSeconds,
                                jwksRateLimitBucketSize = jwksRateLimitBucketSize,
                                jwksConnectTimeoutMs = jwksConnectTimeoutMs,
                                jwksReadTimeoutMs = jwksReadTimeoutMs,
                                jwksAllowInsecureInternal = allowInsecureInternalJwks,
                            )
                        } else {
                            null
                        }
                }
            } else {
                null
            }

        val corsRaw = ctx.get("cors.allowedOrigins", "CORS_ALLOWED_ORIGINS") ?: ""
        val corsOrigins = corsRaw.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        if (corsOrigins.isEmpty()) {
            ctx.errors += "Missing required configuration: cors.allowedOrigins (or env CORS_ALLOWED_ORIGINS)"
        } else if (environment == AppEnvironment.PRODUCTION && corsOrigins.contains("*")) {
            ctx.errors += "CORS_ALLOWED_ORIGINS cannot contain '*' when APP_ENV=production."
        }
        val corsTrustForwardedHeaders =
            ctx.parseStrictBoolean("cors.trustForwardedHeaders", "CORS_TRUST_FORWARDED_HEADERS", default = false)
        val corsConfig =
            if (corsOrigins.isNotEmpty() && !(environment == AppEnvironment.PRODUCTION && corsOrigins.contains("*"))) {
                CorsConfig(
                    allowedOrigins = corsOrigins,
                    trustForwardedHeaders = corsTrustForwardedHeaders,
                )
            } else {
                null
            }

        val rateLimitConfig =
            RateLimitConfig(
                defaultRequestsPerMinute =
                    ctx.parseInt("rateLimit.defaultRequestsPerMinute", "RATE_LIMIT_DEFAULT_RPM", default = 120),
                authRequestsPerMinute =
                    ctx.parseInt("rateLimit.authRequestsPerMinute", "RATE_LIMIT_AUTH_RPM", default = 10),
                mutationsRequestsPerMinute =
                    ctx.parseInt("rateLimit.mutationsRequestsPerMinute", "RATE_LIMIT_MUTATIONS_RPM", default = 60),
                publicBootstrapRequestsPerMinute =
                    ctx.parseInt("rateLimit.publicBootstrapRequestsPerMinute", "RATE_LIMIT_PUBLIC_BOOTSTRAP_RPM", default = 60),
                refillPeriodSeconds =
                    ctx.parseLong("rateLimit.refillPeriodSeconds", "RATE_LIMIT_REFILL_SECONDS", default = 60L),
            )

        val anonTtlHours =
            ctx.parseLong(
                propertyKey = "auth.anonymous.ttlHours",
                envKey = "ANON_ACCOUNT_TTL_HOURS",
                default = AnonymousAuthConfig.DEFAULT_TTL_HOURS,
                min = AnonymousAuthConfig.MIN_TTL_HOURS,
            )
        val anonTtlValid =
            if (anonTtlHours > AnonymousAuthConfig.MAX_TTL_HOURS) {
                ctx.errors +=
                    "Invalid ANON_ACCOUNT_TTL_HOURS='$anonTtlHours'. " +
                    "Must be between ${AnonymousAuthConfig.MIN_TTL_HOURS} and ${AnonymousAuthConfig.MAX_TTL_HOURS} hours."
                false
            } else {
                anonTtlHours >= AnonymousAuthConfig.MIN_TTL_HOURS
            }
        val anonPepper =
            ctx
                .get("auth.anonymous.deviceHashPepper", "ANON_DEVICE_HASH_PEPPER")
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: AnonymousAuthConfig.DEFAULT_DEV_PEPPER
        val anonPreviousPepper =
            ctx
                .get("auth.anonymous.previousDeviceHashPepper", "ANON_DEVICE_HASH_PREVIOUS_PEPPER")
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
        val anonPreviousPepperValid =
            if (anonPreviousPepper != null && anonPreviousPepper == anonPepper) {
                ctx.errors +=
                    "Invalid ANON_DEVICE_HASH_PREVIOUS_PEPPER: must differ from ANON_DEVICE_HASH_PEPPER."
                false
            } else {
                true
            }
        val defaultBaseTtl =
            if (anonTtlValid) {
                minOf(AnonymousAuthConfig.DEFAULT_BASE_TTL_HOURS, anonTtlHours)
            } else {
                AnonymousAuthConfig.DEFAULT_BASE_TTL_HOURS
            }
        val anonBaseTtlHours =
            ctx.parseLong(
                propertyKey = "auth.anonymous.baseTtlHours",
                envKey = "ANON_ACCOUNT_BASE_TTL_HOURS",
                default = defaultBaseTtl,
                min = AnonymousAuthConfig.MIN_TTL_HOURS,
            )
        val anonBaseTtlValid =
            if (anonTtlValid && anonBaseTtlHours > anonTtlHours) {
                ctx.errors +=
                    "Invalid ANON_ACCOUNT_BASE_TTL_HOURS='$anonBaseTtlHours'. " +
                    "Must be <= ANON_ACCOUNT_TTL_HOURS ($anonTtlHours)."
                false
            } else {
                anonBaseTtlHours >= AnonymousAuthConfig.MIN_TTL_HOURS
            }
        val anonCleanupIntervalSeconds =
            ctx.parseLong(
                propertyKey = "auth.anonymous.cleanupIntervalSeconds",
                envKey = "ANON_CLEANUP_INTERVAL_SECONDS",
                default = AnonymousAuthConfig.DEFAULT_CLEANUP_INTERVAL_SECONDS,
                min = 1L,
            )
        val anonRevokedRetentionSeconds =
            ctx.parseLong(
                propertyKey = "auth.anonymous.revokedRetentionSeconds",
                envKey = "ANON_REVOKED_RETENTION_SECONDS",
                default = AnonymousAuthConfig.DEFAULT_REVOKED_RETENTION_SECONDS,
                min = 0L,
            )
        val anonDeviceRpm =
            ctx.parseInt(
                propertyKey = "rateLimit.authAnonymousDeviceRequestsPerMinute",
                envKey = "RATE_LIMIT_AUTH_ANONYMOUS_DEVICE_RPM",
                default = AnonymousAuthConfig.DEFAULT_DEVICE_RPM,
                min = 1,
            )

        val anonymousAuthConfig =
            if (
                anonTtlValid &&
                anonBaseTtlValid &&
                anonPreviousPepperValid &&
                anonCleanupIntervalSeconds > 0L &&
                anonRevokedRetentionSeconds >= 0L &&
                anonDeviceRpm > 0
            ) {
                AnonymousAuthConfig(
                    ttlHours = anonTtlHours,
                    baseTtlHours = anonBaseTtlHours,
                    deviceHashPepper = anonPepper,
                    previousDeviceHashPepper = anonPreviousPepper,
                    cleanupIntervalSeconds = anonCleanupIntervalSeconds,
                    revokedRetentionSeconds = anonRevokedRetentionSeconds,
                    deviceRequestsPerMinute = anonDeviceRpm,
                )
            } else {
                null
            }

        return SecurityConfigSection(
            jwt = jwtConfig,
            authProvider = resolvedAuthProvider,
            cors = corsConfig,
            rateLimit = rateLimitConfig,
            anonymousAuth = anonymousAuthConfig,
        )
    }
}
