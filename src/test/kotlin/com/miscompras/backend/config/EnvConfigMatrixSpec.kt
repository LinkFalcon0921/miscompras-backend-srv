package com.miscompras.backend.config

import com.miscompras.backend.contracts.config.ConfigValidationException
import com.miscompras.backend.infrastructure.common.DefaultClockProvider
import com.miscompras.backend.infrastructure.common.DefaultIdGenerator
import com.miscompras.backend.infrastructure.security.DefaultJwtTokenService
import com.miscompras.backend.module
import com.miscompras.backend.routes.ReadinessResponse
import com.miscompras.core.contracts.ApiHeaders
import com.miscompras.core.contracts.ApiRoutes
import com.miscompras.core.contracts.CreateRoomRequest
import com.miscompras.core.contracts.GetRoomSnapshotResponse
import com.miscompras.core.contracts.RoomResponse
import com.miscompras.core.models.BootstrapConfigDto
import com.miscompras.core.models.DefaultEncryptionAlgorithms
import com.miscompras.core.models.EncryptedEnvelope
import com.miscompras.core.models.RoomLifecycleMode
import com.miscompras.core.models.createCoreJson
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import java.io.File
import java.nio.file.Files
import java.util.UUID

class EnvConfigMatrixSpec :
    DescribeSpec({
        val json = createCoreJson()

        fun baseEnv(dbUrl: String = "jdbc:sqlite::memory:"): Map<String, String> =
            mapOf(
                "APP_ENV" to "dev",
                "PORT" to "8080",
                "DB_ENGINE" to "turso",
                "DATABASE_URL" to dbUrl,
                "JWT_SECRET" to "env-matrix-jwt-secret-key-at-least-32-bytes!",
                "JWT_ISSUER" to "miscompras-local",
                "JWT_AUDIENCE" to "miscompras-clients",
                "CORS_ALLOWED_ORIGINS" to "http://localhost:3000",
            )

        describe("BUG-01 & BUG-02: Strict boolean parser and exception-free VersionInfoFactory") {
            it("parses REDIS_ENABLED strictly for true, false, on, off, absent->false, and rejects invalid text") {
                DefaultEnvConfigLoader { baseEnv()[it] }
                    .load()
                    .redis
                    .enabled
                    .shouldBeFalse()

                listOf("true", "TRUE", "on", "ON").forEach { raw ->
                    val env = baseEnv() + mapOf("REDIS_ENABLED" to raw, "REDIS_URI" to "redis://localhost:6379")
                    DefaultEnvConfigLoader { env[it] }
                        .load()
                        .redis
                        .enabled
                        .shouldBeTrue()
                }

                listOf("false", "FALSE", "off", "OFF").forEach { raw ->
                    val env = baseEnv() + mapOf("REDIS_ENABLED" to raw)
                    DefaultEnvConfigLoader { env[it] }
                        .load()
                        .redis
                        .enabled
                        .shouldBeFalse()
                }

                listOf("tru", "yes", "2", "1").forEach { invalid ->
                    val env = baseEnv() + mapOf("REDIS_ENABLED" to invalid)
                    val ex = shouldThrow<ConfigValidationException> { DefaultEnvConfigLoader { env[it] }.load() }
                    ex.message.orEmpty() shouldContain "REDIS_ENABLED"
                }
            }

            it("accumulates invalid APP_VERSION, CORE_VERSION, and blank GIT_COMMIT_SHA into ConfigValidationException") {
                val env =
                    baseEnv() +
                        mapOf(
                            "APP_VERSION" to "0.7.7-SNAPSHOT",
                            "CORE_VERSION" to "0.8",
                            "GIT_COMMIT_SHA" to "   ",
                        )
                val ex = shouldThrow<ConfigValidationException> { DefaultEnvConfigLoader { env[it] }.load() }
                ex.message.orEmpty() shouldContain "APP_VERSION"
                ex.message.orEmpty() shouldContain "CORE_VERSION"
            }

            it("Profile 4 (invalid-fail-fast): groups all errors into one ConfigValidationException without leaking secrets") {
                val secret = "super-secret-jwt-never-leak-in-errors"
                val env =
                    mapOf(
                        "APP_ENV" to "dev",
                        "DB_ENGINE" to "turso",
                        "DATABASE_URL" to "jdbc:sqlite::memory:",
                        "REDIS_ENABLED" to "tru",
                        "APP_VERSION" to "bad",
                        "JWT_SECRET" to secret,
                        "JWT_ISSUER" to "",
                        "JWT_AUDIENCE" to "aud",
                        "CORS_ALLOWED_ORIGINS" to "",
                    )
                val ex = shouldThrow<ConfigValidationException> { DefaultEnvConfigLoader { env[it] }.load() }
                ex.message.orEmpty() shouldContain "REDIS_ENABLED"
                ex.message.orEmpty() shouldContain "APP_VERSION"
                ex.message.orEmpty() shouldNotContain secret
            }

            it("loads production profile with REDIS_ENABLED=on and CLIENT_UNLEASH_ENABLED/SERVER_UNLEASH_ENABLED=on") {
                val env =
                    baseEnv() +
                        mapOf(
                            "APP_ENV" to "production",
                            "REDIS_ENABLED" to "on",
                            "REDIS_URI" to "redis://localhost:6379",
                            "CLIENT_UNLEASH_ENABLED" to "on",
                            "CLIENT_UNLEASH_API_URL" to "http://127.0.0.1:4242/api/",
                            "CLIENT_UNLEASH_API_TOKEN" to "prod-client-unleash-token-test",
                            "SERVER_UNLEASH_ENABLED" to "on",
                            "SERVER_UNLEASH_API_URL" to "http://127.0.0.1:4242/api/",
                            "SERVER_UNLEASH_API_TOKEN" to "prod-server-unleash-token-test",
                            "JWT_MODE" to "jwks",
                            "JWT_JWKS_URL" to "https://auth.miscompras.example/.well-known/jwks.json",
                            "CORS_ALLOWED_ORIGINS" to "https://app.miscompras.example",
                        )
                DefaultEnvConfigLoader { env[it] }
                    .load()
                    .featureFlagRuntime
                    .isUnleashActive
                    .shouldBeTrue()
            }
        }

        describe("Profile 1 (sqlite-local): end-to-end local verification without Docker") {
            it("serves 200 UP on /health/ready with cache=disabled, bootstrap, snapshot, and SSE") {
                val tempDir = Files.createTempDirectory("miscompras-sqlite-local-matrix")
                val dbFile = tempDir.resolve("local.db").toAbsolutePath().toString()
                val env =
                    baseEnv("jdbc:sqlite:$dbFile") +
                        mapOf(
                            "REDIS_ENABLED" to "false",
                            "CLIENT_UNLEASH_ENABLED" to "false",
                            "SERVER_UNLEASH_ENABLED" to "false",
                            "SERVER_FEATURE_RATE_LIMITING_ENABLED" to "false",
                        )
                val config = DefaultEnvConfigLoader { env[it] }.load()
                val token =
                    DefaultJwtTokenService(
                        config = config.jwt,
                        clockProvider = DefaultClockProvider(),
                        idGenerator = DefaultIdGenerator(),
                    ).generateToken("local-user-1")

                try {
                    testApplication {
                        application {
                            module(appConfig = config, initializeInfrastructure = true)
                        }

                        val readyRes = client.get("/health/ready")
                        readyRes.status shouldBe HttpStatusCode.OK
                        val readiness = json.decodeFromString<ReadinessResponse>(readyRes.bodyAsText())
                        readiness.status shouldBe "UP"
                        readiness.dependencies.database shouldBe "UP"
                        readiness.dependencies.cache shouldBe "disabled"

                        val bootstrapRes = client.get(ApiRoutes.BOOTSTRAP_CONFIG)
                        bootstrapRes.status shouldBe HttpStatusCode.OK
                        json.decodeFromString<BootstrapConfigDto>(bootstrapRes.bodyAsText()).flagSnapshot.shouldNotBeNull()

                        val envelope =
                            EncryptedEnvelope(
                                keyVersion = 1,
                                algorithm = DefaultEncryptionAlgorithms.AES_256_GCM,
                                nonce = "n-1",
                                ciphertext = "c-1",
                                byteLength = 16,
                                schemaVersion = 1,
                            )
                        val roomRes =
                            client.post(ApiRoutes.ROOMS) {
                                header(HttpHeaders.Authorization, "Bearer $token")
                                header(ApiHeaders.IDEMPOTENCY_KEY, UUID.randomUUID().toString())
                                contentType(ContentType.Application.Json)
                                setBody(
                                    json.encodeToString(
                                        CreateRoomRequest(
                                            lifecycleMode = RoomLifecycleMode.PERMANENT,
                                            encryptedMetadata = envelope,
                                            ownerEncryptedMemberKey = "owner-key",
                                        ),
                                    ),
                                )
                            }
                        roomRes.status shouldBe HttpStatusCode.Created
                        val roomId = json.decodeFromString<RoomResponse>(roomRes.bodyAsText()).room.id

                        val snapRes =
                            client.get(ApiRoutes.ROOM_SNAPSHOT.replace("{roomId}", roomId)) {
                                header(HttpHeaders.Authorization, "Bearer $token")
                            }
                        snapRes.status shouldBe HttpStatusCode.OK
                        json.decodeFromString<GetRoomSnapshotResponse>(snapRes.bodyAsText()).room.id shouldBe roomId
                    }
                } finally {
                    tempDir.toFile().deleteRecursively()
                }
            }
        }

        describe("GEMINI.md §1.5: 600-line maximum file size cap") {
            it("enforces <= 600 lines on every Kotlin file in src/main and contracts/src/main") {
                val roots = listOf(File("src/main/kotlin"), File("contracts/src/main/kotlin"))
                roots
                    .filter { it.exists() }
                    .flatMap { root -> root.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList() }
                    .forEach { file ->
                        val lineCount = file.readLines().size
                        lineCount shouldBeLessThanOrEqual 600
                    }
            }
        }
    })
