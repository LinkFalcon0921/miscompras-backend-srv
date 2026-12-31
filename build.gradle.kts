plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    alias(ktorLibs.plugins.ktor)
    alias(libs.plugins.ktlint)
    alias(libs.plugins.kover)
    id("com.miscompras.core.consumer")
}

group = "com.miscompras.backend"
version = providers.gradleProperty("version").get()

application {
    mainClass.set("com.miscompras.backend.ApplicationKt")
}

kotlin {
    jvmToolchain(21)
}

miscomprasCore {
    // Nivel 1 (opcional): si se deja vacío o comentado,
    // cae a Nivel 2 (core.version / CORE_VERSION) en gradle.properties
    // y luego a Nivel 3 (miscompras-core en gradle/libs.versions.toml).
    // coreVersion.set("0.1.0")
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
val integrationTestImplementation =
    configurations.named("integrationTestImplementation") {
        extendsFrom(configurations.testImplementation.get())
    }
val integrationTestRuntimeOnly =
    configurations.named("integrationTestRuntimeOnly") {
        extendsFrom(configurations.testRuntimeOnly.get())
    }

dependencies {
    // Internal pure contracts module (zero concrete infrastructure dependencies)
    implementation(project(":contracts"))

    // Ktor Server (CIO engine + modular plugins via ktorLibs catalog)
    implementation(ktorLibs.server.cio)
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
    implementation(libs.jwks.rsa)
    implementation(ktorLibs.server.sse)
    implementation(ktorLibs.server.forwardedHeader)
    implementation(ktorLibs.server.defaultHeaders)
    implementation(ktorLibs.client.core)
    implementation(ktorLibs.client.cio)
    implementation(ktorLibs.client.contentNegotiation)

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
    implementation(libs.sqlite.jdbc)
    implementation(libs.bundles.flyway)

    // Redis (Lettuce + Netty BOM + Reactive Coroutines)
    implementation(platform(libs.netty.bom))
    implementation(libs.lettuce.core)
    implementation(libs.kotlinx.coroutines.reactive)
    implementation(libs.kotlinx.datetime)

    // Feature Flags (official Unleash JVM SDK)
    implementation(libs.unleash.client.java)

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

val integrationTest =
    tasks.register<Test>("integrationTest") {
        description = "Runs Docker-backed integration tests using Testcontainers (PostgreSQL & Valkey)."
        group = LifecycleBasePlugin.VERIFICATION_GROUP
        testClassesDirs = sourceSets["integrationTest"].output.classesDirs
        classpath = sourceSets["integrationTest"].runtimeClasspath
        shouldRunAfter(tasks.test)
        useJUnitPlatform()
    }

val testSqliteLocal =
    tasks.register<Test>("testSqliteLocal") {
        description = "Runs fast local SQLite verification suite without Docker, Turso, or Supabase."
        group = LifecycleBasePlugin.VERIFICATION_GROUP
        testClassesDirs = sourceSets["test"].output.classesDirs
        classpath = sourceSets["test"].runtimeClasspath
        useJUnitPlatform()
        filter {
            includeTestsMatching("com.miscompras.backend.config.EnvConfigMatrixSpec")
            includeTestsMatching("com.miscompras.backend.config.LogbackConfigurationSpec")
            includeTestsMatching("com.miscompras.backend.routes.RoomSnapshotRoutesSpec")
            includeTestsMatching("com.miscompras.backend.routes.RoomSseRoutesSpec")
            includeTestsMatching("com.miscompras.backend.routes.AnonymousAuthRoutesSpec")
            includeTestsMatching("com.miscompras.backend.auth.AnonymousHardeningAndAuthManagerSpec")
            includeTestsMatching("com.miscompras.backend.auth.AnonymousSessionExpirationSpec")
            includeTestsMatching("com.miscompras.backend.routes.AnonymousSessionExpirationFlowSpec")
            includeTestsMatching("com.miscompras.backend.auth.AnonymousHardening083Spec")
            includeTestsMatching("com.miscompras.backend.auth.RauthyOidcFlowSpec")
            includeTestsMatching("com.miscompras.backend.flags.EnvBootstrapFlagsSpec")
            includeTestsMatching("com.miscompras.backend.concurrency.AsyncHardeningAndSolidSpec")
        }
    }

val testDockerEnvMatrix =
    tasks.register<Test>("testDockerEnvMatrix") {
        description = "Runs Docker/Testcontainers 4-profile environment matrix verification."
        group = LifecycleBasePlugin.VERIFICATION_GROUP
        testClassesDirs = sourceSets["integrationTest"].output.classesDirs
        classpath = sourceSets["integrationTest"].runtimeClasspath
        shouldRunAfter(tasks.test)
        useJUnitPlatform()
        filter {
            includeTestsMatching("com.miscompras.backend.integration.DockerEnvMatrixIntegrationSpec")
        }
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
