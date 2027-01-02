package com.miscompras.backend.contracts.config

import com.miscompras.core.models.FlagPlatform

/**
 * Canonical feature flags governing standard backend and client-exposed behaviors.
 *
 * Key conventions:
 * - Remote providers (Unleash, GrowthBook):
 *   - `CLIENT` (`FlagPlatform.MOBILE`): [name] in `UPPER_SNAKE_CASE` (no `feature.` or `FEATURE_` prefix).
 *   - `BACKEND` (`FlagPlatform.BACKEND`): [propertyKey] dot-separated (no `feature.` prefix).
 * - `.env` overrides:
 *   - `BACKEND` flags use `SERVER_FEATURE_` prefix via [envKey].
 *   - `CLIENT` overrides use `FEATURE_` prefix.
 *
 * @property propertyKey Canonical dot-separated key used in remote providers for `FlagPlatform.BACKEND` and `.properties`.
 * @property envKey Key used in `.env` or OS environment variables (`SERVER_FEATURE_*`).
 * @property defaultEnabled Safe default when neither providers nor `.env` specify a value.
 * @property platforms Platforms where this flag applies (`CLIENT`, `BACKEND`, or both).
 */
enum class FeatureFlagKeys(
    val propertyKey: String,
    val envKey: String,
    val defaultEnabled: Boolean,
    val platforms: Array<FlagPlatform>,
) {
    /** Enables Ktor HTTP rate limiting buckets (`default`, `auth`, `mutations`). */
    RATE_LIMIT_ENABLED(
        propertyKey = "rate.limit.enabled",
        envKey = "SERVER_FEATURE_RATE_LIMITING_ENABLED",
        defaultEnabled = true,
        platforms = arrayOf(FlagPlatform.BACKEND),
    ),

    /** Enables distributed/local cache layer; when false, backend can operate with safe NoOp cache. */
    CACHE_ENABLED(
        propertyKey = "cache.enabled",
        envKey = "SERVER_FEATURE_CACHE_ENABLED",
        defaultEnabled = true,
        platforms = arrayOf(FlagPlatform.BACKEND),
    ),

    /** Enables real-time Server-Sent Events (SSE) room fan-out. */
    SSE_REALTIME_ENABLED(
        propertyKey = "sse.enabled",
        envKey = "SERVER_FEATURE_SSE_ENABLED",
        defaultEnabled = true,
        platforms = arrayOf(FlagPlatform.BACKEND, FlagPlatform.MOBILE),
    ),

    /** Routes `TransactionMode.ReadOnlyReplica` queries to configured read replicas when available. */
    READ_REPLICA_ROUTING_ENABLED(
        propertyKey = "db.readReplicaRouting.enabled",
        envKey = "SERVER_FEATURE_DB_READ_REPLICA_ROUTING_ENABLED",
        defaultEnabled = false,
        platforms = arrayOf(FlagPlatform.BACKEND),
    ),

    /** Enables Turso local embedded replica synchronization when running on `TURSO_LIBSQL`. */
    TURSO_EMBEDDED_REPLICA_ENABLED(
        propertyKey = "db.tursoEmbeddedReplica.enabled",
        envKey = "SERVER_FEATURE_DB_TURSO_EMBEDDED_REPLICA_ENABLED",
        defaultEnabled = false,
        platforms = arrayOf(FlagPlatform.BACKEND),
    ),

    /** Enforces non-blank `EncryptedEnvelope.aad` on all E2EE payloads to bind ciphertexts to room/card context. */
    E2EE_STRICT_AAD_REQUIRED(
        propertyKey = "e2ee.strictaad.required",
        envKey = "SERVER_FEATURE_E2EE_STRICT_AAD_REQUIRED",
        defaultEnabled = false,
        platforms = arrayOf(FlagPlatform.BACKEND, FlagPlatform.MOBILE),
    ),

    /** Enforces `X-Client-Attestation` verification on protected endpoints. */
    CLIENT_ATTESTATION_ENFORCED(
        propertyKey = "security.MOBILEAttestationEnforced",
        envKey = "SERVER_FEATURE_SECURITY_CLIENT_ATTESTATION_ENFORCED",
        defaultEnabled = false,
        platforms = arrayOf(FlagPlatform.BACKEND, FlagPlatform.MOBILE),
    ),

    /** Enables encrypted cloud media backup endpoints (`MEDIA_UPLOAD` / `MEDIA_DOWNLOAD`). */
    CLOUD_MEDIA_BACKUP_ENABLED(
        propertyKey = "media.cloudBackupEnabled",
        envKey = "SERVER_FEATURE_MEDIA_CLOUD_BACKUP_ENABLED",
        defaultEnabled = false,
        platforms = arrayOf(FlagPlatform.BACKEND, FlagPlatform.MOBILE),
    ),

    /** Triggers automatic room key rotation when an ephemeral member's access expires. */
    KEY_ROTATION_ON_EPHEMERAL_EXPIRY(
        propertyKey = "e2ee.keyrotation.onephemeral.expiry",
        envKey = "SERVER_FEATURE_E2EE_KEY_ROTATION_ON_EPHEMERAL_EXPIRY",
        defaultEnabled = false,
        platforms = arrayOf(FlagPlatform.BACKEND, FlagPlatform.MOBILE),
    ),

    /** Enables anonymous device-bound sessions (`POST /v1/auth/anonymous`, `/refresh`, `/logout`). */
    AUTH_ANONYMOUS_ENABLED(
        propertyKey = "auth.anonymous.enabled",
        envKey = "SERVER_FEATURE_AUTH_ANONYMOUS_ENABLED",
        defaultEnabled = false,
        platforms = arrayOf(FlagPlatform.BACKEND, FlagPlatform.MOBILE),
    ),

    /** Enables dynamic anonymous TTL (`24h` base -> `72h` upon room creation or invite redemption). */
    AUTH_ANONYMOUS_DYNAMIC_TTL_ENABLED(
        propertyKey = "auth.anonymous.dynamicttl.enabled",
        envKey = "SERVER_FEATURE_AUTH_ANONYMOUS_DYNAMIC_TTL_ENABLED",
        defaultEnabled = false,
        platforms = arrayOf(FlagPlatform.BACKEND, FlagPlatform.MOBILE),
    ),

    /** Enables Rauthy OIDC BFF endpoints (`/v1/auth/rauthy/login`, `/callback`, `/exchange`, `/refresh`, `/logout`). */
    AUTH_RAUTHY_OIDC_ENABLED(
        propertyKey = "auth.rauthy.enabled",
        envKey = "SERVER_FEATURE_AUTH_RAUTHY_ENABLED",
        defaultEnabled = false,
        platforms = arrayOf(FlagPlatform.BACKEND, FlagPlatform.MOBILE),
    ),

    /** Enables in-memory caching of `/health/ready` snapshots (TTL controlled by `health.readiness.cache.ttl.ms`). */
    HEALTH_READINESS_CACHE_ENABLED(
        propertyKey = "health.readiness.cache.enabled",
        envKey = "SERVER_FEATURE_HEALTH_READINESS_CACHE_ENABLED",
        defaultEnabled = true,
        platforms = arrayOf(FlagPlatform.BACKEND),
    ),
    ;

    companion object {
        fun backendFlags(): List<FeatureFlagKeys> = entries.filter { FlagPlatform.BACKEND in it.platforms }

        fun clientFlags(): List<FeatureFlagKeys> = entries.filter { FlagPlatform.MOBILE in it.platforms }
    }
}
