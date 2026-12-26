package com.miscompras.backend.config

import com.miscompras.backend.contracts.common.VersionInfo
import com.miscompras.backend.contracts.config.AppEnvironment

/**
 * Exception-free factory for [VersionInfo] that accumulates format/blankness violations into
 * [errors] instead of throwing raw `IllegalArgumentException` outside [ConfigValidationException].
 */
internal object VersionInfoFactory {
    private val SEMVER_REGEX: Regex = Regex("^\\d+\\.\\d+\\.\\d+$")

    fun create(
        serviceVersion: String,
        coreVersion: String,
        environment: AppEnvironment?,
        commitSha: String?,
        errors: MutableList<String>,
    ): VersionInfo? {
        val normalizedService = serviceVersion.trim()
        val normalizedCore = coreVersion.trim()
        val normalizedSha = commitSha?.trim()

        if (!SEMVER_REGEX.matches(normalizedService)) {
            errors += "Invalid APP_VERSION='$serviceVersion'. Must match MAJOR.MINOR.HOTFIX."
        }
        if (!SEMVER_REGEX.matches(normalizedCore)) {
            errors += "Invalid CORE_VERSION='$coreVersion'. Must match MAJOR.MINOR.HOTFIX."
        }
        if (normalizedSha != null && normalizedSha.isBlank()) {
            errors += "Invalid GIT_COMMIT_SHA. Must be null or non-blank."
        }

        if (environment == null ||
            !SEMVER_REGEX.matches(normalizedService) ||
            !SEMVER_REGEX.matches(normalizedCore) ||
            (normalizedSha != null && normalizedSha.isBlank())
        ) {
            return null
        }

        return VersionInfo(
            serviceVersion = normalizedService,
            coreVersion = normalizedCore,
            environment = environment,
            commitSha = normalizedSha,
        )
    }
}
