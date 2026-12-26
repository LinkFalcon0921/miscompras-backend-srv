package com.miscompras.buildlogic

import org.gradle.api.Plugin
import org.gradle.api.initialization.Settings
import org.gradle.api.provider.Provider
import java.net.URI

class MiscomprasCoreRepositoriesPlugin : Plugin<Settings> {
    override fun apply(settings: Settings) {
        val useLocalCore =
            settings.providers
                .gradleProperty("useLocalCore")
                .nonBlank()
                .map { it.equals("true", ignoreCase = true) }
                .orElse(false)
                .get()

        val useMavenLocalCore =
            settings.providers
                .gradleProperty("useMavenLocalCore")
                .nonBlank()
                .map { it.equals("true", ignoreCase = true) }
                .orElse(false)
                .get()

        val owner =
            settings.providers
                .gradleProperty("gpr.owner")
                .nonBlank()
                .orElse(settings.providers.environmentVariable("GPR_OWNER").nonBlank())
                .orElse(settings.providers.environmentVariable("GITHUB_REPOSITORY_OWNER").nonBlank())
                .map { it.lowercase() }
                .orNull

        if (owner == null && !useLocalCore && !useMavenLocalCore) {
            error(
                "Missing GitHub Packages owner for miscompras-shared-core. " +
                    "Configure 'gpr.owner' (Gradle property), 'GPR_OWNER', or 'GITHUB_REPOSITORY_OWNER' (env), " +
                    "pass -PuseMavenLocalCore=true for local mavenLocal resolution, " +
                    "or pass -PuseLocalCore=true for local composite builds.",
            )
        }

        if (useMavenLocalCore) {
            settings.dependencyResolutionManagement.repositories.mavenLocal {
                content {
                    includeGroup(CORE_GROUP)
                }
            }
        }

        val gprUser =
            settings.providers
                .gradleProperty("gpr.user")
                .nonBlank()
                .orElse(settings.providers.environmentVariable("GPR_USER").nonBlank())
                .orElse(settings.providers.environmentVariable("GITHUB_ACTOR").nonBlank())
                .orNull

        val gprKey =
            settings.providers
                .gradleProperty("gpr.key")
                .nonBlank()
                .orElse(settings.providers.environmentVariable("GPR_KEY").nonBlank())
                .orElse(settings.providers.environmentVariable("GITHUB_TOKEN").nonBlank())
                .orNull

        if (owner != null) {
            settings.dependencyResolutionManagement.repositories.maven {
                name = "GitHubPackages"
                url = URI.create("https://maven.pkg.github.com/$owner/miscompras-shared-core")
                credentials {
                    username = gprUser
                    password = gprKey
                }
                content {
                    includeGroup(CORE_GROUP)
                }
            }
        }

        if (useLocalCore) {
            val localCorePath =
                settings.providers
                    .gradleProperty("localCorePath")
                    .nonBlank()
                    .orElse(DEFAULT_LOCAL_CORE_PATH)
                    .get()
            val localCoreDir = settings.rootDir.resolve(localCorePath).normalize()
            require(localCoreDir.exists()) {
                "useLocalCore=true was specified, but local core directory does not exist at ${localCoreDir.absolutePath}"
            }
            settings.includeBuild(localCoreDir)
        }
    }

    private fun Provider<String>.nonBlank(): Provider<String> =
        map { it.trim() }.filter { it.isNotEmpty() }

    private companion object {
        const val CORE_GROUP = "com.miscompras.core"
        const val DEFAULT_LOCAL_CORE_PATH = "../miscompras-shared-core"
    }
}
