package com.miscompras.backend.contracts.common

import com.miscompras.backend.contracts.config.AppEnvironment

/**
 * Immutable runtime build and dependency metadata exposed for diagnostics, startup logs,
 * and health/bootstrap responses.
 *
 * Keeps the backend service version strictly decoupled from the consumed `com.miscompras.core`
 * version (resolved independently by the `build-logic` `miscomprasCore` plugin).
 *
 * @property serviceName Logical service identifier (non-blank, e.g. `"miscompras-backend-srv"`).
 * @property serviceVersion Strict `MAJOR.MINOR.HOTFIX` version of the backend service.
 * @property coreVersion Strict `MAJOR.MINOR.HOTFIX` version of `com.miscompras.core`.
 * @property environment Active deployment profile ([AppEnvironment]).
 * @property commitSha Optional VCS commit hash injected at build/deploy time.
 */
data class VersionInfo(
    val serviceName: String = DEFAULT_SERVICE_NAME,
    val serviceVersion: String,
    val coreVersion: String,
    val environment: AppEnvironment,
    val commitSha: String? = null,
) {
    init {
        require(serviceName.isNotBlank()) { "VersionInfo.serviceName must not be blank." }
        require(SEMVER_REGEX.matches(serviceVersion)) {
            "VersionInfo.serviceVersion='$serviceVersion' must match MAJOR.MINOR.HOTFIX."
        }
        require(SEMVER_REGEX.matches(coreVersion)) {
            "VersionInfo.coreVersion='$coreVersion' must match MAJOR.MINOR.HOTFIX."
        }
        require(commitSha == null || commitSha.isNotBlank()) {
            "VersionInfo.commitSha must be null or non-blank."
        }
    }

    companion object {
        const val DEFAULT_SERVICE_NAME: String = "miscompras-backend-srv"
        const val DEFAULT_SERVICE_VERSION: String = "0.7.2"
        const val DEFAULT_CORE_VERSION: String = "0.7.1"
        private val SEMVER_REGEX: Regex = Regex("^\\d+\\.\\d+\\.\\d+$")
    }
}
