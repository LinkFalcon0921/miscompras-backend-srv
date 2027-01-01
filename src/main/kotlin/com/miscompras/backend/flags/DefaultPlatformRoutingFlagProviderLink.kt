package com.miscompras.backend.flags

import com.miscompras.core.contracts.flags.FlagProviderLink
import com.miscompras.core.models.FlagEvaluationContext
import com.miscompras.core.models.FlagPlatform
import com.miscompras.core.models.FlagSnapshot
import com.miscompras.core.models.FlagValue

/**
 * Routes `FlagEvaluationContext.platform` (`MOBILE` vs `BACKEND`) to its dedicated
 * [FlagProviderLink] chain (`FLAG_PROVIDERS` vs `SERVER_FLAG_PROVIDERS`).
 */
class DefaultPlatformRoutingFlagProviderLink(
    private val mobileChain: FlagProviderLink,
    private val backendChain: FlagProviderLink,
) : FlagProviderLink {
    override val sourceName: String = "platform-router"

    override fun evaluate(
        key: String,
        context: FlagEvaluationContext,
    ): FlagValue? = chainFor(context.platform).evaluate(key, context)

    override fun evaluateSnapshot(context: FlagEvaluationContext): FlagSnapshot? = chainFor(context.platform).evaluateSnapshot(context)

    private fun chainFor(platform: FlagPlatform): FlagProviderLink =
        when (platform) {
            FlagPlatform.MOBILE -> mobileChain
            FlagPlatform.BACKEND -> backendChain
        }
}
