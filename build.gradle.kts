plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    alias(ktorLibs.plugins.ktor)
    alias(libs.plugins.ktlint)
    alias(libs.plugins.kover)
    `maven-publish`
}

group = "com.miscompras.backend"
version = providers.gradleProperty("version").get()

application {
    mainClass.set("com.miscompras.backend.ApplicationKt")
}

kotlin {
    jvmToolchain(21)
}

ktor {
    fatJar {
        archiveFileName.set("miscompras-backend-all.jar")
    }
}

sourceSets {
    create("integrationTest") {
        kotlin.srcDir("src/integrationTest/kotlin")
        resources.srcDir("src/integrationTest/resources")
        compileClasspath += sourceSets["main"].output + sourceSets["test"].output
        runtimeClasspath += sourceSets["main"].output + sourceSets["test"].output
    }
}

// ✅ Sin warnings en Gradle 9.8.1+ (lazy y compatible con dependencies { })
val integrationTestImplementation = configurations.named("integrationTestImplementation") {
    extendsFrom(configurations.testImplementation.get())
}
val integrationTestRuntimeOnly = configurations.named("integrationTestRuntimeOnly") {
    extendsFrom(configurations.testRuntimeOnly.get())
}

publishing {
    repositories {
        maven {
            val user = providers.gradleProperty("gpr.user").getOrNull() ?: System.getenv("USERNAME")
            val passwordKey = providers.gradleProperty("gpr.key").getOrNull() ?: System.getenv("TOKEN")


            name = "GitHubPackages"
            url = uri("https://maven.pkg.github.com/$user/miscompras-shared-core")
            credentials {
                username = user
                password = passwordKey
            }
        }
    }
    publications {
        register<MavenPublication>("gpr") {
            from(components["java"])
        }
    }
}

dependencies {
    // Shared Core (com.miscompras.core)
    implementation(libs.bundles.miscompras.core)

    // Ktor Server (CIO engine + modular plugins via ktorLibs catalog)
    implementation(ktorLibs.server.cio)
    implementation(ktorLibs.server.netty)
    implementation(ktorLibs.server.core)
    implementation(ktorLibs.server.contentNegotiation)
    implementation(ktorLibs.serialization.kotlinx.json)
    implementation(ktorLibs.server.callLogging)
    implementation(ktorLibs.server.callId)
    implementation(ktorLibs.server.cors)
    implementation(ktorLibs.server.statusPages)
    implementation(ktorLibs.server.rateLimit)
    implementation(ktorLibs.server.auth)
    implementation(ktorLibs.server.auth.jwt)
    implementation(ktorLibs.server.sse)
    implementation(ktorLibs.server.forwardedHeader)
    implementation(ktorLibs.server.defaultHeaders)

    // Logging
    implementation(libs.bundles.logging)

    // Dependency Injection (Koin BOM)
    implementation(platform(libs.koin.bom))
    implementation(libs.koin.ktor)
    implementation(libs.koin.logger.slf4j)

    // Persistence (Exposed BOM + HikariCP + PostgreSQL + Flyway)
    implementation(platform(libs.exposed.bom))
    implementation(libs.bundles.exposed)
    implementation(platform(libs.kotlin.bom))

    implementation(libs.hikaricp)
    implementation(libs.postgresql)
    implementation(libs.bundles.flyway)

    // Redis (Lettuce + Reactive Coroutines)
    implementation(libs.lettuce.core)
    implementation(libs.kotlinx.coroutines.reactive)
    implementation(libs.kotlinx.datetime)

    // Unit & Local Endpoint Tests
    testImplementation(platform(libs.kotest.bom))
    testImplementation(libs.bundles.kotest)
    testImplementation(libs.mockk)
    testImplementation(platform(libs.koin.bom))
    testImplementation(libs.koin.test)
    testImplementation(ktorLibs.server.testHost)
    testImplementation(ktorLibs.client.core)
    testImplementation(ktorLibs.client.cio)
    testImplementation(ktorLibs.client.contentNegotiation)

    // Integration Tests (Testcontainers: PostgreSQL + Redis)
    integrationTestImplementation(platform(libs.testcontainers.bom))
    integrationTestImplementation(libs.bundles.testcontainers)
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
}

val integrationTest = tasks.register<Test>("integrationTest") {
    description = "Runs Docker-backed integration tests using Testcontainers (PostgreSQL & Redis)."
    group = LifecycleBasePlugin.VERIFICATION_GROUP
    testClassesDirs = sourceSets["integrationTest"].output.classesDirs
    classpath = sourceSets["integrationTest"].runtimeClasspath
    shouldRunAfter(tasks.test)
    useJUnitPlatform()
}

tasks.named("check") {
    dependsOn(integrationTest)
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
