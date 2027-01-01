package com.miscompras.backend.contracts.common

import com.miscompras.backend.contracts.config.AppEnvironment
import java.io.InputStream
import java.util.Properties

/**
 * Immutable runtime build and dependency metadata exposed for diagnostics, startup logs,
 * and health/bootstrap responses.
 *
 * Resolves default versions dynamically from `.env` / OS environment variables (`APP_VERSION`,
 * `CORE_VERSION`) or the build-generated `version-info.properties` (sourced from `gradle.properties`
 * and `gradle/libs.versions.toml`), without hardcoding release versions in source code.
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
        const val VERSION_RESOURCE_PATH: String = "version-info.properties"
        private val SEMVER_REGEX: Regex = Regex("^\\d+\\.\\d+\\.\\d+$")

        private val buildDefaults: Pair<String, String> by lazy {
            loadBuildDefaults()
        }

        /** Default service version resolved from build-generated `version-info.properties` (`gradle.properties`). */
        val DEFAULT_SERVICE_VERSION: String
            get() = buildDefaults.first

        /** Default core version resolved from build-generated `version-info.properties` (`libs.versions.toml`). */
        val DEFAULT_CORE_VERSION: String
            get() = buildDefaults.second

        /**
         * Resolves a [VersionInfo] instance using [envProvider] (`APP_VERSION`, `CORE_VERSION`,
         * `GIT_COMMIT_SHA`) first, falling back to [propertiesStream] (`version-info.properties`).
         */
        fun resolve(
            environment: AppEnvironment,
            serviceName: String = DEFAULT_SERVICE_NAME,
            envProvider: (String) -> String? = System::getenv,
            propertiesStream: () -> InputStream? = ::defaultPropertiesStream,
        ): VersionInfo {
            val (buildService, buildCore) = loadBuildDefaults(propertiesStream)
            val serviceVersion =
                envProvider("APP_VERSION")?.trim()?.takeIf { it.isNotEmpty() } ?: buildService
            val coreVersion =
                envProvider("CORE_VERSION")?.trim()?.takeIf { it.isNotEmpty() } ?: buildCore
            val commitSha =
                envProvider("GIT_COMMIT_SHA")?.trim()?.takeIf { it.isNotEmpty() }
            return VersionInfo(
                serviceName = serviceName,
                serviceVersion = serviceVersion,
                coreVersion = coreVersion,
                environment = environment,
                commitSha = commitSha,
            )
        }

        /**
         * Parameterized factory for creating [VersionInfo] instances in unit and integration tests.
         */
        fun forTest(
            serviceVersion: String = DEFAULT_SERVICE_VERSION,
            coreVersion: String = DEFAULT_CORE_VERSION,
            environment: AppEnvironment = AppEnvironment.LOCAL,
            serviceName: String = DEFAULT_SERVICE_NAME,
            commitSha: String? = null,
        ): VersionInfo =
            VersionInfo(
                serviceName = serviceName,
                serviceVersion = serviceVersion,
                coreVersion = coreVersion,
                environment = environment,
                commitSha = commitSha,
            )

        private fun defaultPropertiesStream(): InputStream? =
            VersionInfo::class.java.classLoader?.getResourceAsStream(VERSION_RESOURCE_PATH)

        private fun loadBuildDefaults(propertiesStream: () -> InputStream? = ::defaultPropertiesStream): Pair<String, String> {
            val props = Properties()
            propertiesStream()?.use { props.load(it) }
            val service =
                props.getProperty("serviceVersion")?.trim()?.takeIf { SEMVER_REGEX.matches(it) }
                    ?: "0.0.0"
            val core =
                props.getProperty("coreVersion")?.trim()?.takeIf { SEMVER_REGEX.matches(it) }
                    ?: "0.0.0"
            return service to core
        }
    }
}
