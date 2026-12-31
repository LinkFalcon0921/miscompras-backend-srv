package com.miscompras.backend.contracts.config

import com.miscompras.core.models.FeatureFlagsConfig
import com.miscompras.core.models.InviteDurationPreset

/**
 * Canonical feature flags governing standard backend behaviors.
 *
 * Every flag follows the hierarchical configuration rule:
 * 1. `.properties` via [propertyKey]
 * 2. `.env` / OS environment variable via [envKey]
 * 3. [defaultEnabled] (safe fallback only)
 *
 * @property wireKey Canonical key exposed in [FeatureFlagsConfig.flagsMap] for client bootstrap.
 * @property propertyKey Key used in `.properties` files (Priority 1).
 * @property envKey Key used in `.env` or OS environment variables (Priority 2).
 * @property defaultEnabled Safe default when neither `.properties` nor env specifies a value.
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
    RATE_LIMITING_ENABLED(
        wireKey = "rate_limiting_enabled",
        propertyKey = "feature.rateLimiting.enabled",
        envKey = "FEATURE_RATE_LIMITING_ENABLED",
        defaultEnabled = true,
    ),

    /** Enables distributed/local cache layer; when false, backend can operate with safe NoOp cache. */
    CACHE_ENABLED(
        wireKey = "cache_enabled",
        propertyKey = "feature.cache.enabled",
        envKey = "FEATURE_CACHE_ENABLED",
        defaultEnabled = true,
    ),

    /** Enables real-time Server-Sent Events (SSE) room fan-out. */
    SSE_REALTIME_ENABLED(
        wireKey = "sse_realtime_enabled",
        propertyKey = "feature.sse.enabled",
        envKey = "FEATURE_SSE_ENABLED",
        defaultEnabled = true,
        exposeInBootstrap = true,
    ),

    /** Routes `TransactionMode.ReadOnlyReplica` queries to configured read replicas when available. */
    READ_REPLICA_ROUTING_ENABLED(
        wireKey = "read_replica_routing_enabled",
        propertyKey = "feature.db.readReplicaRouting.enabled",
        envKey = "FEATURE_DB_READ_REPLICA_ROUTING_ENABLED",
        defaultEnabled = false,
    ),

    /** Enables Turso local embedded replica synchronization when running on `TURSO_LIBSQL`. */
    TURSO_EMBEDDED_REPLICA_ENABLED(
        wireKey = "turso_embedded_replica_enabled",
        propertyKey = "feature.db.tursoEmbeddedReplica.enabled",
        envKey = "FEATURE_DB_TURSO_EMBEDDED_REPLICA_ENABLED",
        defaultEnabled = false,
    ),

    /** Enforces non-blank `EncryptedEnvelope.aad` on all E2EE payloads to bind ciphertexts to room/card context. */
    E2EE_STRICT_AAD_REQUIRED(
        wireKey = "e2ee_strict_aad_required",
        propertyKey = "feature.e2ee.strictAadRequired",
        envKey = "FEATURE_E2EE_STRICT_AAD_REQUIRED",
        defaultEnabled = false,
        exposeInBootstrap = true,
    ),

    /** Enforces `X-Client-Attestation` verification on protected endpoints. */
    CLIENT_ATTESTATION_ENFORCED(
        wireKey = "client_attestation_enforced",
        propertyKey = "feature.security.clientAttestationEnforced",
        envKey = "FEATURE_SECURITY_CLIENT_ATTESTATION_ENFORCED",
        defaultEnabled = false,
        exposeInBootstrap = true,
    ),

    /** Enables encrypted cloud media backup endpoints (`MEDIA_UPLOAD` / `MEDIA_DOWNLOAD`). */
    CLOUD_MEDIA_BACKUP_ENABLED(
        wireKey = "cloud_media_backup_enabled",
        propertyKey = "feature.media.cloudBackupEnabled",
        envKey = "FEATURE_MEDIA_CLOUD_BACKUP_ENABLED",
        defaultEnabled = false,
        exposeInBootstrap = true,
    ),

    /** Triggers automatic room key rotation when an ephemeral member's access expires. */
    KEY_ROTATION_ON_EPHEMERAL_EXPIRY(
        wireKey = "key_rotation_on_ephemeral_expiry",
        propertyKey = "feature.e2ee.keyRotationOnEphemeralExpiry",
        envKey = "FEATURE_E2EE_KEY_ROTATION_ON_EPHEMERAL_EXPIRY",
        defaultEnabled = false,
        exposeInBootstrap = true,
    ),

    /** Enables anonymous device-bound sessions (`POST /v1/auth/anonymous`, `/refresh`, `/logout`). */
    AUTH_ANONYMOUS_ENABLED(
        wireKey = "auth_anonymous_enabled",
        propertyKey = "feature.auth.anonymous.enabled",
        envKey = "FEATURE_AUTH_ANONYMOUS_ENABLED",
        defaultEnabled = false,
        exposeInBootstrap = true,
    ),

    /** Enables dynamic anonymous TTL (`24h` base -> `72h` upon room creation or invite redemption). */
    AUTH_ANONYMOUS_DYNAMIC_TTL_ENABLED(
        wireKey = "auth_anonymous_dynamic_ttl_enabled",
        propertyKey = "feature.auth.anonymous.dynamicTtlEnabled",
        envKey = "FEATURE_AUTH_ANONYMOUS_DYNAMIC_TTL_ENABLED",
        defaultEnabled = false,
        exposeInBootstrap = true,
    ),

    /** Enables Rauthy OIDC BFF endpoints (`/v1/auth/rauthy/login`, `/callback`, `/exchange`, `/refresh`, `/logout`). */
    AUTH_RAUTHY_OIDC_ENABLED(
        wireKey = "auth_rauthy_oidc_enabled",
        propertyKey = "feature.auth.rauthy.enabled",
        envKey = "FEATURE_AUTH_RAUTHY_OIDC_ENABLED",
        defaultEnabled = false,
        exposeInBootstrap = true,
    ),
}

/**
 * Pure port for evaluating standard and custom runtime feature flags.
 *
 * Implementations must be stateless/injected via Koin (zero `object` singletons) and
 * backed by the hierarchical configuration loaded at startup (or a dynamic store in future phases).
 */
interface FeatureFlagProvider {
    /** Evaluates a canonical [BackendFeatureFlag]. */
    fun isEnabled(flag: BackendFeatureFlag): Boolean

    /** Evaluates an arbitrary custom feature flag key, returning [default] if undefined. */
    fun isEnabled(
        flagKey: String,
        default: Boolean = false,
    ): Boolean

    /** Returns an immutable snapshot of all known flags (`wireKey -> enabled`). */
    fun snapshot(): Map<String, Boolean>

    /**
     * Bridges backend feature flags into `com.miscompras.core.models.FeatureFlagsConfig`
     * for client bootstrap responses (`GET /v1/bootstrap/config`), exposing only client-safe flags.
     */
    @Deprecated(
        message =
            "Replaced by FlagSnapshot via FeatureFlagEvaluator / EnvBootstrapFlagProviderLink " +
                "(com.miscompras.core:0.7.0). Scheduled for removal in 0.8.x/0.9.x.",
    )
    @Suppress("DEPRECATION")
    fun toCoreFeatureFlagsConfig(
        allowedInviteDurations: List<InviteDurationPreset> = InviteDurationPreset.DEFAULT_PRESETS,
    ): FeatureFlagsConfig {
        val publicFlags =
            BackendFeatureFlag.entries
                .filter { it.exposeInBootstrap }
                .associate { flag -> flag.wireKey to isEnabled(flag) }
        return FeatureFlagsConfig(
            flagsMap = publicFlags,
            allowedInviteDurations = allowedInviteDurations,
            keyRotationOnEphemeralExpiry = isEnabled(BackendFeatureFlag.KEY_ROTATION_ON_EPHEMERAL_EXPIRY),
        )
    }
}
