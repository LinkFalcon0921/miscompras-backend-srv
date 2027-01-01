package com.miscompras.backend.contracts.config

/**
 * Canonical feature flags governing standard backend and client-exposed behaviors.
 *
 * Key conventions:
 * - Remote providers (Unleash, GrowthBook):
 *   - `MOBILE` (`exposeInBootstrap = true`): [wireKey] in `snake_case` (no `feature.` or `FEATURE_` prefix).
 *   - `BACKEND`: [propertyKey] dot-separated (no `feature.` prefix).
 * - `.env` overrides:
 *   - `BACKEND` flags use `SERVER_FEATURE_` prefix via [envKey].
 *   - `MOBILE` overrides use `FEATURE_` prefix.
 *
 * @property wireKey Canonical `snake_case` key exposed to Mobile / `/v1/bootstrap/config`.
 * @property propertyKey Canonical dot-separated key used in remote providers for `FlagPlatform.BACKEND` and `.properties`.
 * @property envKey Key used in `.env` or OS environment variables (`SERVER_FEATURE_*`).
 * @property defaultEnabled Safe default when neither providers nor `.env` specify a value.
 * @property exposeInBootstrap Whether this flag may be surfaced to clients via `/v1/bootstrap/config`.
 */
enum class BackendFeatureFlag(
    val wireKey: String,
    val propertyKey: String,
    val envKey: String,
    val defaultEnabled: Boolean,
    val exposeInBootstrap: Boolean = false,
) {
    /** Enables Ktor HTTP rate limiting buckets (`default`, `auth`, `mutations`). */
    RATE_LIMIT_ENABLED(
        wireKey = "rate_limiting_enabled",
        propertyKey = "rate.limit.enabled",
        envKey = "SERVER_FEATURE_RATE_LIMITING_ENABLED",
        defaultEnabled = true,
    ),

    /** Enables distributed/local cache layer; when false, backend can operate with safe NoOp cache. */
    CACHE_ENABLED(
        wireKey = "cache_enabled",
        propertyKey = "cache.enabled",
        envKey = "SERVER_FEATURE_CACHE_ENABLED",
        defaultEnabled = true,
    ),

    /** Enables real-time Server-Sent Events (SSE) room fan-out. */
    SSE_REALTIME_ENABLED(
        wireKey = "sse_realtime_enabled",
        propertyKey = "sse.enabled",
        envKey = "SERVER_FEATURE_SSE_ENABLED",
        defaultEnabled = true,
        exposeInBootstrap = true,
    ),

    /** Routes `TransactionMode.ReadOnlyReplica` queries to configured read replicas when available. */
    READ_REPLICA_ROUTING_ENABLED(
        wireKey = "read_replica_routing_enabled",
        propertyKey = "db.readReplicaRouting.enabled",
        envKey = "SERVER_FEATURE_DB_READ_REPLICA_ROUTING_ENABLED",
        defaultEnabled = false,
    ),

    /** Enables Turso local embedded replica synchronization when running on `TURSO_LIBSQL`. */
    TURSO_EMBEDDED_REPLICA_ENABLED(
        wireKey = "turso_embedded_replica_enabled",
        propertyKey = "db.tursoEmbeddedReplica.enabled",
        envKey = "SERVER_FEATURE_DB_TURSO_EMBEDDED_REPLICA_ENABLED",
        defaultEnabled = false,
    ),

    /** Enforces non-blank `EncryptedEnvelope.aad` on all E2EE payloads to bind ciphertexts to room/card context. */
    E2EE_STRICT_AAD_REQUIRED(
        wireKey = "e2ee_strict_aad_required",
        propertyKey = "e2ee.strictAadRequired",
        envKey = "SERVER_FEATURE_E2EE_STRICT_AAD_REQUIRED",
        defaultEnabled = false,
        exposeInBootstrap = true,
    ),

    /** Enforces `X-Client-Attestation` verification on protected endpoints. */
    CLIENT_ATTESTATION_ENFORCED(
        wireKey = "client_attestation_enforced",
        propertyKey = "security.clientAttestationEnforced",
        envKey = "SERVER_FEATURE_SECURITY_CLIENT_ATTESTATION_ENFORCED",
        defaultEnabled = false,
        exposeInBootstrap = true,
    ),

    /** Enables encrypted cloud media backup endpoints (`MEDIA_UPLOAD` / `MEDIA_DOWNLOAD`). */
    CLOUD_MEDIA_BACKUP_ENABLED(
        wireKey = "cloud_media_backup_enabled",
        propertyKey = "media.cloudBackupEnabled",
        envKey = "SERVER_FEATURE_MEDIA_CLOUD_BACKUP_ENABLED",
        defaultEnabled = false,
        exposeInBootstrap = true,
    ),

    /** Triggers automatic room key rotation when an ephemeral member's access expires. */
    KEY_ROTATION_ON_EPHEMERAL_EXPIRY(
        wireKey = "key_rotation_on_ephemeral_expiry",
        propertyKey = "e2ee.keyRotationOnEphemeralExpiry",
        envKey = "SERVER_FEATURE_E2EE_KEY_ROTATION_ON_EPHEMERAL_EXPIRY",
        defaultEnabled = false,
        exposeInBootstrap = true,
    ),

    /** Enables anonymous device-bound sessions (`POST /v1/auth/anonymous`, `/refresh`, `/logout`). */
    AUTH_ANONYMOUS_ENABLED(
        wireKey = "auth_anonymous_enabled",
        propertyKey = "auth.anonymous.enabled",
        envKey = "SERVER_FEATURE_AUTH_ANONYMOUS_ENABLED",
        defaultEnabled = false,
        exposeInBootstrap = true,
    ),

    /** Enables dynamic anonymous TTL (`24h` base -> `72h` upon room creation or invite redemption). */
    AUTH_ANONYMOUS_DYNAMIC_TTL_ENABLED(
        wireKey = "auth_anonymous_dynamic_ttl_enabled",
        propertyKey = "auth.anonymous.dynamicTtlEnabled",
        envKey = "SERVER_FEATURE_AUTH_ANONYMOUS_DYNAMIC_TTL_ENABLED",
        defaultEnabled = false,
        exposeInBootstrap = true,
    ),

    /** Enables Rauthy OIDC BFF endpoints (`/v1/auth/rauthy/login`, `/callback`, `/exchange`, `/refresh`, `/logout`). */
    AUTH_RAUTHY_OIDC_ENABLED(
        wireKey = "auth_rauthy_oidc_enabled",
        propertyKey = "auth.rauthy.enabled",
        envKey = "SERVER_FEATURE_AUTH_RAUTHY_ENABLED",
        defaultEnabled = false,
        exposeInBootstrap = true,
    ),
}
