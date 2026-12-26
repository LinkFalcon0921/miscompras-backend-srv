package com.miscompras.backend.flags

import com.miscompras.core.contracts.flags.ScopedFlagManager
import com.miscompras.core.models.FlagEvaluationContext

/**
 * Factory port for creating [ScopedFlagManager] instances without importing `:shared-domain`
 * outside the Koin composition root (`di/SharedCoreModule.kt`).
 */
interface ScopedFlagManagerFactory {
    fun create(
        scope: String,
        context: FlagEvaluationContext,
        separator: String? = null,
        allowedKeys: Set<String> = emptySet(),
    ): ScopedFlagManager
}

/**
 * Named Koin qualifiers for feature flag DI bindings.
 */
object FlagQualifiers {
    const val BOOTSTRAP_SCOPED_FLAGS: String = "bootstrapScopedFlags"
    const val BACKEND_SCOPED_FLAGS: String = "backendScopedFlags"
    const val FLAG_ACCESS_ERROR_LINK: String = "flagAccessErrorLink"
}
