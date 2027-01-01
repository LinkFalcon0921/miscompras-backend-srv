package com.miscompras.backend.flags

import com.miscompras.backend.contracts.common.ClockProvider
import com.miscompras.backend.contracts.config.FlagFailureKind
import com.miscompras.backend.contracts.config.FlagKeyMapper
import com.miscompras.backend.contracts.config.FlagProviderKind
import com.miscompras.backend.contracts.config.FlagResilienceCache
import com.miscompras.backend.contracts.config.StickyFallbackPolicy
import com.miscompras.core.contracts.flags.FlagAccessError
import com.miscompras.core.contracts.flags.FlagAccessException
import com.miscompras.core.contracts.flags.FlagProviderLink
import com.miscompras.core.models.FlagEvaluationContext
import com.miscompras.core.models.FlagPlatform
import com.miscompras.core.models.FlagSnapshot
import com.miscompras.core.models.FlagValue
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory

/**
 * Resilient, ordered [FlagProviderLink] executing a platform-specific list of providers
 * (`FLAG_PROVIDERS` or `SERVER_FLAG_PROVIDERS`) with:
 * - Split sticky-key cooldowns (`SEARCH_ERROR` vs `NOT_FOUND`)
 * - Structured `WARN`/`INFO`/`DEBUG` visibility when flags fail or are missing
 * - Last-resort bounded [FlagResilienceCache] fallback with pre-expiry revalidation
 */
class DefaultResilientFlagProviderChain(
    private val platform: FlagPlatform,
    private val orderedProviders: List<Pair<FlagProviderKind, FlagProviderLink>>,
    private val keyMapper: FlagKeyMapper,
    private val stickyPolicy: StickyFallbackPolicy,
    private val resilienceCache: FlagResilienceCache,
    private val flagSafetyPolicy: FlagSafetyPolicy,
    private val clockProvider: ClockProvider,
) : FlagProviderLink {
    override val sourceName: String =
        "chain:${platform.name.lowercase()}[${orderedProviders.joinToString(",") { it.first.wireName }}]"

    override fun evaluate(
        key: String,
        context: FlagEvaluationContext,
    ): FlagValue? {
        val normalizedKey = keyMapper.toProviderKey(key, context.platform)
        if (normalizedKey.isEmpty() || flagSafetyPolicy.isProhibitedKey(normalizedKey)) {
            return null
        }

        val nowMs = clockProvider.nowEpochMillis()
        val contextKey = flagSafetyPolicy.buildSafeContextKey(context)
        var anyFailure = false

        for ((kind, provider) in orderedProviders) {
            if (stickyPolicy.shouldSkip(context.platform, kind, normalizedKey, nowMs)) {
                continue
            }
            try {
                val value = provider.evaluate(normalizedKey, context)
                if (value != null) {
                    stickyPolicy.recordOutcome(context.platform, kind, normalizedKey, failureKind = null, nowMs = nowMs)
                    resilienceCache.put(context.platform, normalizedKey, contextKey, value, nowMs)
                    return value
                }
                stickyPolicy.recordOutcome(
                    context.platform,
                    kind,
                    normalizedKey,
                    failureKind = FlagFailureKind.NOT_FOUND,
                    nowMs = nowMs,
                )
            } catch (ex: CancellationException) {
                throw ex
            } catch (ex: FlagAccessException) {
                if (ex.error is FlagAccessError.Unauthorized || ex.error is FlagAccessError.Ineligible) {
                    throw ex
                }
                anyFailure = true
                stickyPolicy.recordOutcome(
                    context.platform,
                    kind,
                    normalizedKey,
                    failureKind = FlagFailureKind.SEARCH_ERROR,
                    nowMs = nowMs,
                )
                logger.warn(
                    "Flag provider error: platform={} provider={} key={} error={}",
                    context.platform.name.lowercase(),
                    kind.wireName,
                    normalizedKey,
                    ex.error::class.simpleName,
                )
            } catch (ex: Exception) {
                anyFailure = true
                stickyPolicy.recordOutcome(
                    context.platform,
                    kind,
                    normalizedKey,
                    failureKind = FlagFailureKind.SEARCH_ERROR,
                    nowMs = nowMs,
                )
                logger.warn(
                    "Flag provider unexpected failure: platform={} provider={} key={} message={}",
                    context.platform.name.lowercase(),
                    kind.wireName,
                    normalizedKey,
                    ex.message,
                )
            }
        }

        val minCooldown = stickyPolicy.minRemainingCooldownMs(context.platform, normalizedKey, nowMs)
        val cached =
            resilienceCache.getIfValid(
                platform = context.platform,
                key = normalizedKey,
                contextKey = contextKey,
                minRemainingCooldownMs = minCooldown,
                nowMs = nowMs,
            )
        if (cached != null) {
            logger.warn(
                "Serving flag from resilience cache after chain miss/failure: platform={} key={}",
                context.platform.name.lowercase(),
                normalizedKey,
            )
            return cached
        }

        if (anyFailure) {
            logger.warn(
                "All flag providers failed for key; returning default (false): platform={} key={}",
                context.platform.name.lowercase(),
                normalizedKey,
            )
        } else {
            logger.debug(
                "Flag key not found in any configured provider; returning default (false): platform={} key={}",
                context.platform.name.lowercase(),
                normalizedKey,
            )
        }
        return null
    }

    override fun evaluateSnapshot(context: FlagEvaluationContext): FlagSnapshot? {
        val nowMs = clockProvider.nowEpochMillis()
        val contextKey = flagSafetyPolicy.buildSafeContextKey(context)
        var lastSnapshot: FlagSnapshot? = null

        for ((kind, provider) in orderedProviders) {
            if (stickyPolicy.shouldSkip(context.platform, kind, SNAPSHOT_KEY, nowMs)) {
                continue
            }
            try {
                val snapshot = provider.evaluateSnapshot(context)
                if (snapshot != null && snapshot.flags.isNotEmpty()) {
                    stickyPolicy.recordOutcome(context.platform, kind, SNAPSHOT_KEY, failureKind = null, nowMs = nowMs)
                    resilienceCache.putSnapshot(context.platform, contextKey, snapshot, nowMs)
                    return snapshot
                }
                lastSnapshot = snapshot
                stickyPolicy.recordOutcome(
                    context.platform,
                    kind,
                    SNAPSHOT_KEY,
                    failureKind = FlagFailureKind.NOT_FOUND,
                    nowMs = nowMs,
                )
            } catch (ex: CancellationException) {
                throw ex
            } catch (ex: FlagAccessException) {
                if (ex.error is FlagAccessError.Unauthorized || ex.error is FlagAccessError.Ineligible) {
                    throw ex
                }
                stickyPolicy.recordOutcome(
                    context.platform,
                    kind,
                    SNAPSHOT_KEY,
                    failureKind = FlagFailureKind.SEARCH_ERROR,
                    nowMs = nowMs,
                )
                logger.warn(
                    "Flag snapshot provider error: platform={} provider={} error={}",
                    context.platform.name.lowercase(),
                    kind.wireName,
                    ex.error::class.simpleName,
                )
            } catch (ex: Exception) {
                stickyPolicy.recordOutcome(
                    context.platform,
                    kind,
                    SNAPSHOT_KEY,
                    failureKind = FlagFailureKind.SEARCH_ERROR,
                    nowMs = nowMs,
                )
                logger.warn(
                    "Flag snapshot provider failure: platform={} provider={} message={}",
                    context.platform.name.lowercase(),
                    kind.wireName,
                    ex.message,
                )
            }
        }

        val minCooldown = stickyPolicy.minRemainingCooldownMs(context.platform, SNAPSHOT_KEY, nowMs)
        val cachedSnapshot =
            resilienceCache.getSnapshotIfValid(
                platform = context.platform,
                contextKey = contextKey,
                minRemainingCooldownMs = minCooldown,
                nowMs = nowMs,
            )
        if (cachedSnapshot != null) {
            logger.warn(
                "Serving flag snapshot from resilience cache: platform={} environment={}",
                context.platform.name.lowercase(),
                context.environment.name.lowercase(),
            )
            return cachedSnapshot.copy(source = RESILIENCE_CACHE_SOURCE)
        }

        return lastSnapshot
            ?: FlagSnapshot(
                environment = context.environment,
                platform = context.platform,
                revision = "empty-${context.platform.name.lowercase()}",
                flags = emptyMap(),
                source = sourceName,
            )
    }

    companion object {
        private const val SNAPSHOT_KEY: String = "__snapshot__"
        const val RESILIENCE_CACHE_SOURCE: String = "resilience-cache"
        private val logger = LoggerFactory.getLogger(DefaultResilientFlagProviderChain::class.java)
    }
}
