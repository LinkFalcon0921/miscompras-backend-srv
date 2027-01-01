package com.miscompras.backend.flags

import com.miscompras.backend.contracts.config.FlagFailureKind
import com.miscompras.backend.contracts.config.FlagProviderKind
import com.miscompras.backend.contracts.config.StickyFallbackPolicy
import com.miscompras.core.models.FlagPlatform
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap

/**
 * Lock-free, bounded [StickyFallbackPolicy] tracking per-provider cooldowns
 * separately for `SEARCH_ERROR` and `NOT_FOUND` outcomes.
 */
class DefaultStickyFallbackPolicy(
    private val searchErrorDelayMs: Long,
    private val notFoundDelayMs: Long,
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
) : StickyFallbackPolicy {
    private data class CooldownKey(
        val platform: FlagPlatform,
        val provider: FlagProviderKind,
        val key: String,
    )

    private data class CooldownEntry(
        val kind: FlagFailureKind,
        val expiresAtMs: Long,
    )

    private val entries = ConcurrentHashMap<CooldownKey, CooldownEntry>()

    override fun shouldSkip(
        platform: FlagPlatform,
        provider: FlagProviderKind,
        key: String,
        nowMs: Long,
    ): Boolean = remainingCooldownMs(platform, provider, key, nowMs) > 0L

    override fun remainingCooldownMs(
        platform: FlagPlatform,
        provider: FlagProviderKind,
        key: String,
        nowMs: Long,
    ): Long {
        val ck = CooldownKey(platform, provider, key)
        val entry = entries[ck] ?: return 0L
        val remaining = entry.expiresAtMs - nowMs
        if (remaining <= 0L) {
            if (entries.remove(ck, entry)) {
                logger.info(
                    "Flag cooldown expired: platform={} provider={} key={} kind={}",
                    platform.name.lowercase(),
                    provider.wireName,
                    key,
                    entry.kind,
                )
            }
            return 0L
        }
        return remaining
    }

    override fun minRemainingCooldownMs(
        platform: FlagPlatform,
        key: String,
        nowMs: Long,
    ): Long {
        var minRemaining = Long.MAX_VALUE
        for (provider in FlagProviderKind.entries) {
            val rem = remainingCooldownMs(platform, provider, key, nowMs)
            if (rem > 0L && rem < minRemaining) {
                minRemaining = rem
            }
        }
        return if (minRemaining == Long.MAX_VALUE) 0L else minRemaining
    }

    override fun recordOutcome(
        platform: FlagPlatform,
        provider: FlagProviderKind,
        key: String,
        failureKind: FlagFailureKind?,
        nowMs: Long,
    ) {
        val ck = CooldownKey(platform, provider, key)
        if (failureKind == null) {
            val removed = entries.remove(ck)
            if (removed != null) {
                logger.info(
                    "Flag provider recovered: platform={} provider={} key={}",
                    platform.name.lowercase(),
                    provider.wireName,
                    key,
                )
            }
            return
        }

        val delayMs =
            when (failureKind) {
                FlagFailureKind.SEARCH_ERROR -> searchErrorDelayMs
                FlagFailureKind.NOT_FOUND -> notFoundDelayMs
            }
        if (delayMs <= 0L) {
            entries.remove(ck)
            return
        }

        evictIfNeeded(nowMs)
        val expiresAt = nowMs + delayMs
        val previous = entries.put(ck, CooldownEntry(failureKind, expiresAt))
        if (previous == null || previous.kind != failureKind) {
            when (failureKind) {
                FlagFailureKind.SEARCH_ERROR ->
                    logger.warn(
                        "Flag provider search error; cooling down: platform={} provider={} key={} delayMs={}",
                        platform.name.lowercase(),
                        provider.wireName,
                        key,
                        delayMs,
                    )
                FlagFailureKind.NOT_FOUND ->
                    logger.debug(
                        "Flag key not found in provider; cooling down: platform={} provider={} key={} delayMs={}",
                        platform.name.lowercase(),
                        provider.wireName,
                        key,
                        delayMs,
                    )
            }
        }
    }

    private fun evictIfNeeded(nowMs: Long) {
        if (entries.size < maxEntries) return
        entries.entries.removeIf { it.value.expiresAtMs <= nowMs }
        if (entries.size >= maxEntries) {
            var toRemove = entries.size - maxEntries + 1
            for (k in entries.keys) {
                if (toRemove <= 0) break
                if (entries.remove(k) != null) toRemove--
            }
        }
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES: Int = 4_096
        private val logger = LoggerFactory.getLogger(DefaultStickyFallbackPolicy::class.java)
    }
}
