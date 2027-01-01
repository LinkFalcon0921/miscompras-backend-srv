package com.miscompras.backend.flags.remote

import com.miscompras.backend.flags.FlagRevisionHasher
import com.miscompras.core.contracts.flags.FlagProviderLink
import com.miscompras.core.models.FlagEvaluationContext
import com.miscompras.core.models.FlagSnapshot
import com.miscompras.core.models.FlagValue
import org.slf4j.LoggerFactory

/**
 * Extensible, LSP-compliant GrowthBook [FlagProviderLink] stub (`sourceName = "growthbook"`).
 *
 * Logs a startup warning when active in `FLAG_PROVIDERS` and returns `null` / empty snapshot
 * so the resilient chain falls through cleanly to the next configured provider without throwing
 * `UnsupportedOperationException`.
 */
class DefaultGrowthBookStubFlagProviderLink(
    private val revisionHasher: FlagRevisionHasher,
) : FlagProviderLink {
    override val sourceName: String = SOURCE_NAME

    init {
        logger.warn(
            "GrowthBook flag provider is configured as an extensible stub (sourceName={}); " +
                "evaluations will fall through to subsequent providers in FLAG_PROVIDERS.",
            sourceName,
        )
    }

    override fun evaluate(
        key: String,
        context: FlagEvaluationContext,
    ): FlagValue? = null

    override fun evaluateSnapshot(context: FlagEvaluationContext): FlagSnapshot =
        FlagSnapshot(
            environment = context.environment,
            platform = context.platform,
            revision = revisionHasher.computeDeterministicRevision(emptyMap(), prefix = sourceName),
            flags = emptyMap(),
            source = sourceName,
        )

    companion object {
        const val SOURCE_NAME: String = "growthbook"
        private val logger = LoggerFactory.getLogger(DefaultGrowthBookStubFlagProviderLink::class.java)
    }
}
