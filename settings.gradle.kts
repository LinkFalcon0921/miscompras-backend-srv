pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

val useLocalCore = providers.gradleProperty("useLocalCore").map { it.toBoolean() }.orElse(false)
val gprOwner = providers.gradleProperty("gpr.owner")
    .orElse(providers.environmentVariable("GPR_OWNER"))
    .orElse("flintcore")
val gprUser = providers.gradleProperty("gpr.user")
    .orElse(providers.environmentVariable("GPR_USER"))
    .orElse(providers.environmentVariable("GITHUB_ACTOR"))
val gprKey = providers.gradleProperty("gpr.key")
    .orElse(providers.environmentVariable("GPR_KEY"))
    .orElse(providers.environmentVariable("GITHUB_TOKEN"))

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        mavenCentral()
        maven {
            name = "GitHubPackages"
            url = uri("https://maven.pkg.github.com/${gprOwner.get()}/miscompras-shared-core")
            credentials {
                username = gprUser.orNull
                password = gprKey.orNull
            }
        }
    }
    versionCatalogs {
        create("ktorLibs") {
            from("io.ktor:ktor-version-catalog:3.6.3")
        }
    }
}

rootProject.name = "miscompras-backend-srv"

if (useLocalCore.get()) {
    val localCoreDir = file("../miscompras-shared-core")
    require(localCoreDir.exists()) {
        "useLocalCore=true was specified, but ../miscompras-shared-core does not exist at ${localCoreDir.absolutePath}"
    }
    includeBuild(localCoreDir)
}
