package com.miscompras.buildlogic

import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.api.provider.Provider

class MiscomprasCoreConsumerPlugin : Plugin<Project> {
    override fun apply(project: Project) {
        val extension =
            project.extensions.create(EXTENSION_NAME, MiscomprasCoreExtension::class.java)

        val catalogDefaultVersion: String? =
            project.extensions
                .findByType(VersionCatalogsExtension::class.java)
                ?.find("libs")
                ?.flatMap { it.findVersion(CATALOG_VERSION_ALIAS) }
                ?.map { it.requiredVersion.trim() }
                ?.filter { it.isNotEmpty() }
                ?.orElse(null)

        extension.group.convention(DEFAULT_CORE_GROUP)
        if (catalogDefaultVersion != null) {
            extension.defaultVersion.convention(catalogDefaultVersion)
        }
        extension.includeModels.convention(true)
        extension.includeContracts.convention(true)
        extension.includeDomain.convention(true)

        val level2PropertyProvider =
            project.providers
                .gradleProperty("core.version")
                .nonBlank()
                .orElse(project.providers.environmentVariable("CORE_VERSION").nonBlank())

        project.afterEvaluate {
            val targetGroup = extension.group.get()
            val level1DslVersion = extension.version.orNull?.trim()?.takeIf { it.isNotEmpty() }
            val level2OverrideVersion = level2PropertyProvider.orNull
            val level3FallbackVersion = extension.defaultVersion.orNull?.trim()?.takeIf { it.isNotEmpty() }

            val resolution: ResolvedCoreVersion =
                when {
                    level1DslVersion != null ->
                        ResolvedCoreVersion(
                            version = level1DslVersion,
                            requestedVersion = level3FallbackVersion ?: level1DslVersion,
                            ruleReason =
                                "Selected via Level 1 (miscomprasCore.coreVersion DSL) by $PLUGIN_ID",
                        )

                    level2OverrideVersion != null ->
                        ResolvedCoreVersion(
                            version = level2OverrideVersion,
                            requestedVersion = level3FallbackVersion ?: level2OverrideVersion,
                            ruleReason =
                                "Selected via Level 2 (core.version / CORE_VERSION) by $PLUGIN_ID",
                        )

                    level3FallbackVersion != null ->
                        ResolvedCoreVersion(
                            version = level3FallbackVersion,
                            requestedVersion = level3FallbackVersion,
                            ruleReason = null,
                        )

                    else ->
                        error(
                            "Unable to resolve version for '$targetGroup'. Set miscomprasCore.coreVersion in " +
                                "build.gradle.kts (Level 1), pass -Pcore.version / CORE_VERSION (Level 2), or " +
                                "declare '$CATALOG_VERSION_ALIAS' in gradle/libs.versions.toml (Level 3).",
                        )
                }

            val overrideVersion = resolution.version
            val overrideReason = resolution.ruleReason
            if (overrideReason != null) {
                project.configurations.configureEach {
                    resolutionStrategy.eachDependency {
                        if (requested.group == targetGroup) {
                            useVersion(overrideVersion)
                            because(overrideReason)
                        }
                    }
                }
            }

            if (extension.includeModels.get()) {
                project.dependencies.add("implementation", "$targetGroup:shared-models:${resolution.requestedVersion}")
            }
            if (extension.includeContracts.get()) {
                project.dependencies.add(
                    "implementation",
                    "$targetGroup:shared-contracts:${resolution.requestedVersion}",
                )
            }
            if (extension.includeDomain.get()) {
                project.dependencies.add("implementation", "$targetGroup:shared-domain:${resolution.requestedVersion}")
            }
        }
    }

    private fun Provider<String>.nonBlank(): Provider<String> =
        map { it.trim() }.filter { it.isNotEmpty() }

    private data class ResolvedCoreVersion(
        val version: String,
        val requestedVersion: String,
        val ruleReason: String?,
    )

    private companion object {
        const val PLUGIN_ID = "com.miscompras.core.consumer"
        const val EXTENSION_NAME = "miscomprasCore"
        const val DEFAULT_CORE_GROUP = "com.miscompras.core"
        const val CATALOG_VERSION_ALIAS = "miscompras-core"
    }
}
