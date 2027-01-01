plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ktlint)
    alias(libs.plugins.kover)
    id("com.miscompras.core.consumer")
}

group = "com.miscompras.backend"
version = rootProject.version

kotlin {
    jvmToolchain(21)
}

val generateVersionInfoProperties =
    tasks.register<WriteProperties>("generateVersionInfoProperties") {
        destinationFile.set(layout.buildDirectory.file("generated/resources/versioninfo/version-info.properties"))
        property("serviceVersion", rootProject.version.toString())
        property(
            "coreVersion",
            libs.versions.miscompras.core
                .get(),
        )
    }

sourceSets {
    main {
        resources.srcDir(
            generateVersionInfoProperties.map {
                it.destinationFile
                    .get()
                    .asFile.parentFile
            },
        )
    }
}

miscomprasCore {
    includeModels.set(true)
    includeContracts.set(true)
    includeDomain.set(false)
}

dependencies {
    implementation(platform(libs.kotlin.bom))
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.datetime)

    testImplementation(platform(libs.kotest.bom))
    testImplementation(libs.bundles.kotest)
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
}

ktlint {
    android.set(false)
    outputToConsole.set(true)
    ignoreFailures.set(false)
}

kover {
    reports {
        verify {
            rule {
                minBound(80)
            }
        }
    }
}
