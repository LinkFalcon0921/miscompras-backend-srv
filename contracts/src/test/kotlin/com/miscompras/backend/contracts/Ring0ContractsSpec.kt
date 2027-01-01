package com.miscompras.backend.contracts

import com.miscompras.backend.contracts.common.AppError
import com.miscompras.backend.contracts.common.InfrastructureError
import com.miscompras.backend.contracts.common.ValidationResult
import com.miscompras.backend.contracts.common.VersionInfo
import com.miscompras.backend.contracts.config.AppEnvironment
import com.miscompras.backend.contracts.config.DatabaseEngine
import com.miscompras.backend.contracts.config.DatabaseEngineConfig
import com.miscompras.backend.contracts.config.FeatureFlagKeys
import com.miscompras.backend.contracts.config.FeatureFlagRuntimeConfig
import com.miscompras.backend.contracts.config.FlagProviderKind
import com.miscompras.backend.contracts.config.PaginationLimitsConfig
import com.miscompras.backend.contracts.config.RedisConfig
import com.miscompras.backend.contracts.config.ServerConfig
import com.miscompras.backend.contracts.config.UnleashSdkConfig
import com.miscompras.backend.contracts.domain.RoomRecord
import com.miscompras.backend.contracts.domain.RoomSnapshotResult
import com.miscompras.core.contracts.ApiErrorCode
import com.miscompras.core.models.DefaultEncryptionAlgorithms
import com.miscompras.core.models.EncryptedEnvelope
import com.miscompras.core.models.FlagPlatform
import com.miscompras.core.models.RoomLifecycleMode
import com.miscompras.core.models.RoomState
import com.miscompras.core.models.ValidationViolation
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf

class Ring0ContractsSpec :
    DescribeSpec({

        describe("VersionInfo and config invariants") {
            it("enforces strict MAJOR.MINOR.HOTFIX format on VersionInfo") {
                val info =
                    VersionInfo(
                        serviceVersion = "0.2.2",
                        coreVersion = "0.2.2",
                        environment = AppEnvironment.STAGING,
                        commitSha = "abc1234",
                    )
                info.serviceName shouldBe VersionInfo.DEFAULT_SERVICE_NAME
                info.commitSha shouldBe "abc1234"

                shouldThrow<IllegalArgumentException> {
                    VersionInfo(serviceVersion = "0.2.2-SNAPSHOT", coreVersion = "0.2.2", environment = AppEnvironment.LOCAL)
                }
                shouldThrow<IllegalArgumentException> {
                    VersionInfo(serviceVersion = "0.2.2", coreVersion = "2.1", environment = AppEnvironment.LOCAL)
                }
                shouldThrow<IllegalArgumentException> {
                    VersionInfo(serviceName = " ", serviceVersion = "0.2.2", coreVersion = "0.2.2", environment = AppEnvironment.LOCAL)
                }
            }

            it("validates DatabaseEngine, Turso pool/PRAGMA guards, ServerConfig and PaginationLimitsConfig") {
                DatabaseEngine.fromString("turso") shouldBe DatabaseEngine.TURSO_LIBSQL
                DatabaseEngine.fromString("POSTGRESQL") shouldBe DatabaseEngine.POSTGRESQL
                DatabaseEngine.TURSO_LIBSQL.migrationFolder shouldBe "sqlite"
                DatabaseEngine.POSTGRESQL.migrationFolder shouldBe "postgresql"
                shouldThrow<IllegalArgumentException> { DatabaseEngine.fromString("mysql") }

                shouldThrow<IllegalArgumentException> {
                    DatabaseEngineConfig.Turso(primaryUrl = "jdbc:sqlite:test.db", maxPoolSize = 0)
                }
                shouldThrow<IllegalArgumentException> {
                    DatabaseEngineConfig.Turso(primaryUrl = "jdbc:sqlite:test.db", busyTimeoutMs = -1L)
                }
                shouldThrow<IllegalArgumentException> {
                    DatabaseEngineConfig.Turso(primaryUrl = "jdbc:sqlite:test.db", syncIntervalSeconds = 0L)
                }
                shouldThrow<IllegalArgumentException> { RedisConfig(inMemoryMaxEntries = 0) }
                shouldThrow<IllegalArgumentException> { RedisConfig(enabled = true, uri = "") }
                shouldThrow<IllegalArgumentException> { ServerConfig(port = 70_000) }
                shouldThrow<IllegalArgumentException> { PaginationLimitsConfig(defaultPageSize = 50, maxPageSize = 20) }
            }
        }

        describe("AppError and ValidationResult") {
            it("maps every AppError subtype deterministically to ApiErrorCode and HTTP status") {
                AppError.InvalidPayload().let {
                    it.errorCode shouldBe ApiErrorCode.INVALID_PAYLOAD
                    it.httpStatus shouldBe 400
                }
                AppError.Unauthorized().httpStatus shouldBe 401
                AppError.Forbidden().let {
                    it.errorCode shouldBe ApiErrorCode.FORBIDDEN
                    it.httpStatus shouldBe 403
                }
                AppError.NotFound("missing").httpStatus shouldBe 404
                AppError.MethodNotAllowed().let {
                    it.errorCode shouldBe ApiErrorCode.INVALID_PAYLOAD
                    it.httpStatus shouldBe 405
                    it.retryable.shouldBeFalse()
                }
                AppError.Conflict(ApiErrorCode.CONFLICT_DELETE_WINS, "deleted").httpStatus shouldBe 409
                AppError.RateLimited().let {
                    it.errorCode shouldBe ApiErrorCode.RATE_LIMIT_EXCEEDED
                    it.httpStatus shouldBe 429
                    it.retryable.shouldBeTrue()
                }
                AppError.InvalidEnvelope(ApiErrorCode.PAYLOAD_BYTE_LIMIT_EXCEEDED, "too big").httpStatus shouldBe 413
                AppError.InvalidEnvelope(ApiErrorCode.INVALID_ENCRYPTED_ENVELOPE, "bad").httpStatus shouldBe 400

                val infraErr = AppError.Infrastructure(InfrastructureError.Timeout("turso", "exec", "timeout"))
                infraErr.errorCode shouldBe ApiErrorCode.SERVICE_UNAVAILABLE
                infraErr.httpStatus shouldBe 503
                val wire = infraErr.toApiErrorResponse(requestId = "req-123")
                wire.details["requestId"] shouldBe "req-123"
            }

            it("combines ValidationResult instances accumulating all violations") {
                val r1 = ValidationResult.Valid
                val r2 = ValidationResult.Invalid(listOf(ValidationViolation("a", "REQUIRED", "Missing a")))
                val r3 = ValidationResult.Invalid(listOf(ValidationViolation("b", "OUT_OF_RANGE", "Invalid b")))

                ValidationResult.combine(r1, r1).isValid.shouldBeTrue()
                val combined = ValidationResult.combine(r1, r2, r3).shouldBeInstanceOf<ValidationResult.Invalid>()
                combined.violations shouldHaveSize 2
                combined.toAppError().errorCode shouldBe ApiErrorCode.VALIDATION_ERROR
            }
        }

        describe("FlagProviderKind and FeatureFlagRuntimeConfig fail-fast validation") {
            it("parses valid provider kinds and lists and rejects invalid ones") {
                FlagProviderKind.fromString("env") shouldBe FlagProviderKind.ENV
                FlagProviderKind.fromString("growthbook") shouldBe FlagProviderKind.GROWTHBOOK
                FlagProviderKind.fromString("UNLEASH") shouldBe FlagProviderKind.UNLEASH
                FlagProviderKind.parseList("unleash, growthbook, env", "FLAG_PROVIDERS") shouldBe
                    listOf(FlagProviderKind.UNLEASH, FlagProviderKind.GROWTHBOOK, FlagProviderKind.ENV)
                shouldThrow<IllegalArgumentException> { FlagProviderKind.fromString("unknown-sdk") }
                shouldThrow<IllegalArgumentException> { FlagProviderKind.parseList(" , ", "FLAG_PROVIDERS") }
            }

            it("validates UnleashSdkConfig URL, token, timeouts, fetch interval, token masking, and secret list") {
                val envDefault = FeatureFlagRuntimeConfig()
                envDefault.clientProviders shouldBe listOf(FlagProviderKind.ENV)
                envDefault.serverProviders shouldBe listOf(FlagProviderKind.ENV)
                envDefault.isUnleashActive.shouldBeFalse()

                val validUnleash =
                    FeatureFlagRuntimeConfig(
                        clientProviders = listOf(FlagProviderKind.UNLEASH, FlagProviderKind.GROWTHBOOK, FlagProviderKind.ENV),
                        serverProviders = listOf(FlagProviderKind.UNLEASH, FlagProviderKind.ENV),
                        clientUnleash =
                            UnleashSdkConfig(
                                enabled = true,
                                apiUrl = "https://flags-client.miscompras.example.com/api/",
                                apiToken = "default:production.super-secret-token",
                            ),
                        serverUnleash =
                            UnleashSdkConfig(
                                enabled = true,
                                apiUrl = "https://flags-server.miscompras.example.com/api/",
                                apiToken = "default:production.server-secret-token",
                            ),
                        backendBootstrapSecrets = listOf("s1", "s2"),
                    )
                validUnleash.isUnleashActive.shouldBeTrue()
                validUnleash.isClientUnleashActive.shouldBeTrue()
                validUnleash.isServerUnleashActive.shouldBeTrue()
                validUnleash.isGrowthBookActive.shouldBeTrue()
                validUnleash.clientUnleash
                    .toString()
                    .contains("super-secret-token")
                    .shouldBeFalse()
                validUnleash.clientUnleash
                    .toString()
                    .contains("***")
                    .shouldBeTrue()

                shouldThrow<IllegalArgumentException> {
                    UnleashSdkConfig(enabled = true, apiUrl = "", apiToken = "tok")
                }
                shouldThrow<IllegalArgumentException> {
                    UnleashSdkConfig(enabled = true, apiUrl = "ftp://bad", apiToken = "tok")
                }
                shouldThrow<IllegalArgumentException> {
                    UnleashSdkConfig(enabled = true, apiUrl = "https://flags.example.com", apiToken = " ")
                }
                shouldThrow<IllegalArgumentException> {
                    UnleashSdkConfig(fetchIntervalSeconds = 0L)
                }
                shouldThrow<IllegalArgumentException> {
                    UnleashSdkConfig(connectTimeoutMs = 0L)
                }
                shouldThrow<IllegalArgumentException> {
                    UnleashSdkConfig(readTimeoutMs = 0L)
                }
                shouldThrow<IllegalArgumentException> {
                    FeatureFlagRuntimeConfig(
                        serverProviders = listOf(FlagProviderKind.UNLEASH, FlagProviderKind.ENV),
                        serverUnleash = UnleashSdkConfig(enabled = false),
                    )
                }
                shouldThrow<IllegalArgumentException> {
                    FeatureFlagRuntimeConfig(
                        clientProviders = listOf(FlagProviderKind.UNLEASH, FlagProviderKind.ENV),
                        clientUnleash = UnleashSdkConfig(enabled = false),
                    )
                }
                shouldThrow<IllegalArgumentException> {
                    FeatureFlagRuntimeConfig(
                        serverProviders = listOf(FlagProviderKind.GROWTHBOOK, FlagProviderKind.ENV),
                    )
                }
                shouldThrow<IllegalArgumentException> {
                    FeatureFlagRuntimeConfig(clientProviders = emptyList())
                }
                shouldThrow<IllegalArgumentException> {
                    FeatureFlagRuntimeConfig(serverProviders = emptyList())
                }
                shouldThrow<IllegalArgumentException> {
                    FeatureFlagRuntimeConfig(searchErrorDelayMs = -1L)
                }
                shouldThrow<IllegalArgumentException> {
                    FeatureFlagRuntimeConfig(notFoundDelayMs = -1L)
                }
                shouldThrow<IllegalArgumentException> {
                    FeatureFlagRuntimeConfig(cachePreExpiryRevalidateMs = -1L)
                }
                shouldThrow<IllegalArgumentException> {
                    FeatureFlagRuntimeConfig(resilienceCacheMaxEntries = 0)
                }
                shouldThrow<IllegalArgumentException> {
                    FeatureFlagRuntimeConfig(resilienceCacheTtlSeconds = 0L)
                }
                shouldThrow<IllegalArgumentException> {
                    FeatureFlagRuntimeConfig(backendBootstrapSecrets = listOf("valid", " "))
                }
                validUnleash.toString().contains("unleash,growthbook,env").shouldBeTrue()
                validUnleash.toString().contains("super-secret-token").shouldBeFalse()
                FeatureFlagKeys.entries
                    .all {
                        it.propertyKey.isNotBlank() && it.envKey.startsWith("SERVER_FEATURE_") && it.platforms.isNotEmpty()
                    }.shouldBeTrue()
                FeatureFlagKeys.backendFlags().size shouldBe FeatureFlagKeys.entries.size
                FeatureFlagKeys.clientFlags().all { FlagPlatform.MOBILE in it.platforms }.shouldBeTrue()
            }
        }

        describe("RoomSnapshotResult invariants") {
            it("enforces snapshotSequence >= room.currentSequence and non-negative serverTimeEpochMs") {
                val room =
                    RoomRecord(
                        id = "r-1",
                        lifecycleMode = RoomLifecycleMode.PERMANENT,
                        ownerUserId = "u-1",
                        status = RoomState.ACTIVE,
                        encryptedMetadata =
                            EncryptedEnvelope(
                                keyVersion = 1,
                                algorithm = DefaultEncryptionAlgorithms.AES_256_GCM,
                                nonce = "n",
                                ciphertext = "c",
                                byteLength = 16,
                                schemaVersion = 1,
                            ),
                        currentSequence = 5L,
                        createdAtEpochMs = 100L,
                        updatedAtEpochMs = 200L,
                    )
                val valid =
                    RoomSnapshotResult(
                        room = room,
                        members = emptyList(),
                        cards = emptyList(),
                        settlements = emptyList(),
                        snapshotSequence = 5L,
                        serverTimeEpochMs = 1_000L,
                    )
                valid.snapshotSequence shouldBe 5L

                shouldThrow<IllegalArgumentException> {
                    RoomSnapshotResult(
                        room = room,
                        members = emptyList(),
                        cards = emptyList(),
                        settlements = emptyList(),
                        snapshotSequence = 4L,
                        serverTimeEpochMs = 1_000L,
                    )
                }
                shouldThrow<IllegalArgumentException> {
                    RoomSnapshotResult(
                        room = room,
                        members = emptyList(),
                        cards = emptyList(),
                        settlements = emptyList(),
                        snapshotSequence = 5L,
                        serverTimeEpochMs = -1L,
                    )
                }
            }
        }
    })
