package com.miscompras.backend.contracts.config

import com.miscompras.core.models.FlagPlatform
import com.miscompras.core.models.FlagSnapshot
import com.miscompras.core.models.FlagValue

/**
 * Pure key-mapping policy separating `MOBILE` (`snake_case` / `FEATURE_*`) and
 * `BACKEND` (dot-separated / `SERVER_FEATURE_*`) flag keys without `feature.` noise
 * in remote providers.
 */
interface FlagKeyMapper {
    fun toProviderKey(
        rawKey: String,
        platform: FlagPlatform,
    ): String

    fun toEnvKey(
        rawKey: String,
        platform: FlagPlatform,
    ): String

    fun fromEnvKey(
        envKey: String,
        platform: FlagPlatform,
    ): String?

    fun canonicalKeyFor(
        flag: BackendFeatureFlag,
        platform: FlagPlatform,
    ): String
}

/**
 * Distinguishes transient provider transport/API errors from missing flag keys
 * so cooldown delays can be tuned independently (`FLAG_PROVIDER_SEARCH_ERROR_DELAY`
 * vs `FLAG_PROVIDER_NOT_FOUND_DELAY`).
 */
enum class FlagFailureKind {
    SEARCH_ERROR,
    NOT_FOUND,
}

/**
 * Bounded, lock-free sticky-key fallback policy tracking per-provider cooldowns
 * independently for search errors and missing keys.
 */
interface StickyFallbackPolicy {
    fun shouldSkip(
        platform: FlagPlatform,
        provider: FlagProviderKind,
        key: String,
        nowMs: Long,
    ): Boolean

    fun remainingCooldownMs(
        platform: FlagPlatform,
        provider: FlagProviderKind,
        key: String,
        nowMs: Long,
    ): Long

    fun minRemainingCooldownMs(
        platform: FlagPlatform,
        key: String,
        nowMs: Long,
    ): Long

    fun recordOutcome(
        platform: FlagPlatform,
        provider: FlagProviderKind,
        key: String,
        failureKind: FlagFailureKind?,
        nowMs: Long,
    )
}

/**
 * Bounded, non-blocking last-resort resilience cache keyed by low-cardinality
 * `FlagEvaluationContext` projections. Enforces pre-expiry revalidation so cached
 * values never mask an upcoming upstream provider retry window.
 */
interface FlagResilienceCache : AutoCloseable {
    fun getIfValid(
        platform: FlagPlatform,
        key: String,
        contextKey: String,
        minRemainingCooldownMs: Long,
        nowMs: Long,
    ): FlagValue?

    fun put(
        platform: FlagPlatform,
        key: String,
        contextKey: String,
        value: FlagValue,
        nowMs: Long,
    )

    fun getSnapshotIfValid(
        platform: FlagPlatform,
        contextKey: String,
        minRemainingCooldownMs: Long,
        nowMs: Long,
    ): FlagSnapshot?

    fun putSnapshot(
        platform: FlagPlatform,
        contextKey: String,
        snapshot: FlagSnapshot,
        nowMs: Long,
    )
}
