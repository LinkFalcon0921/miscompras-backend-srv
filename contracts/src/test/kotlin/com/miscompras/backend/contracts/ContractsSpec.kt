package com.miscompras.backend.contracts

import com.miscompras.backend.contracts.cache.CacheEntryOptions
import com.miscompras.backend.contracts.cache.CacheStore
import com.miscompras.backend.contracts.common.BackendDomainException
import com.miscompras.backend.contracts.common.ContractResult
import com.miscompras.backend.contracts.common.InfrastructureError
import com.miscompras.backend.contracts.config.AppConfig
import com.miscompras.backend.contracts.config.AppEnvironment
import com.miscompras.backend.contracts.config.CacheEngineConfig
import com.miscompras.backend.contracts.config.ConfigValidationException
import com.miscompras.backend.contracts.config.CorsConfig
import com.miscompras.backend.contracts.config.DatabaseEngineConfig
import com.miscompras.backend.contracts.config.JwtConfig
import com.miscompras.backend.contracts.config.RateLimitConfig
import com.miscompras.backend.contracts.health.ComponentHealth
import com.miscompras.backend.contracts.health.HealthCheckable
import com.miscompras.backend.contracts.health.HealthStatus
import com.miscompras.backend.contracts.persistence.MigrationReport
import com.miscompras.backend.contracts.persistence.TransactionIsolation
import com.miscompras.backend.contracts.persistence.TransactionMode
import com.miscompras.backend.contracts.realtime.BroadcastChannel
import com.miscompras.backend.contracts.security.AuthenticatedPrincipalPayload
import com.miscompras.backend.contracts.security.TokenVerificationResult
import com.miscompras.core.contracts.ApiErrorCode
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

class ContractsSpec :
    DescribeSpec({
        describe("common contracts") {
            it("validates BackendDomainException invariants") {
                val ex =
                    BackendDomainException(
                        errorCode = ApiErrorCode.NOT_FOUND,
                        httpStatus = 404,
                        message = "Room not found",
                        retryable = false,
                        details = mapOf("roomId" to "room-1"),
                    )

                ex.errorCode shouldBe ApiErrorCode.NOT_FOUND
                ex.httpStatus shouldBe 404
                ex.message shouldBe "Room not found"
                ex.retryable.shouldBeFalse()
                ex.details shouldBe mapOf("roomId" to "room-1")

                shouldThrow<IllegalArgumentException> {
                    BackendDomainException(ApiErrorCode.INTERNAL_ERROR, 200, "Invalid status")
                }
                shouldThrow<IllegalArgumentException> {
                    BackendDomainException(ApiErrorCode.INTERNAL_ERROR, 500, "   ")
                }
            }

            it("exposes typed outcomes in ContractResult and InfrastructureError") {
                val ok: ContractResult<String, InfrastructureError> = ContractResult.Success("value")
                ok.isSuccess.shouldBeTrue()
                ok.isFailure.shouldBeFalse()
                ok.getOrNull() shouldBe "value"
                ok.errorOrNull().shouldBeNull()

                val err = InfrastructureError.Timeout("turso", "query", "Timed out")
                val fail: ContractResult<String, InfrastructureError> = ContractResult.Failure(err)
                fail.isSuccess.shouldBeFalse()
                fail.isFailure.shouldBeTrue()
                fail.getOrNull().shouldBeNull()
                fail.errorOrNull() shouldBe err
                err.retryable.shouldBeTrue()

                InfrastructureError.Unavailable("redis", "Down").retryable.shouldBeTrue()
                InfrastructureError.Conflict("room", "Version mismatch").retryable.shouldBeFalse()
                InfrastructureError.SerializationFailure("Bad JSON").retryable.shouldBeFalse()
                InfrastructureError.Unexpected("Boom").retryable.shouldBeFalse()
            }
        }

        describe("health contracts") {
            it("evaluates operational and healthy states accurately") {
                HealthStatus.Healthy.label shouldBe "UP"
                HealthStatus.Healthy.isOperational.shouldBeTrue()

                val degraded = HealthStatus.Degraded("high latency")
                degraded.label shouldBe "DEGRADED"
                degraded.isOperational.shouldBeTrue()

                val unhealthy = HealthStatus.Unhealthy("connection refused")
                unhealthy.label shouldBe "DOWN"
                unhealthy.isOperational.shouldBeFalse()

                val healthyComponent = ComponentHealth("turso", HealthStatus.Healthy, latencyMs = 4)
                healthyComponent.isHealthy.shouldBeTrue()

                val unhealthyComponent = ComponentHealth("redis", unhealthy)
                unhealthyComponent.isHealthy.shouldBeFalse()

                val checkable =
                    object : HealthCheckable {
                        override val componentName: String = "turso"

                        override suspend fun checkHealth(): ComponentHealth = healthyComponent
                    }
                checkable.isHealthy().shouldBeTrue()
            }
        }

        describe("config contracts") {
            it("parses AppEnvironment and distinguishes structured logging profiles") {
                AppEnvironment.fromString("local") shouldBe AppEnvironment.LOCAL
                AppEnvironment.fromString(" STAGING ") shouldBe AppEnvironment.STAGING
                AppEnvironment.fromString("PRODUCTION") shouldBe AppEnvironment.PRODUCTION

                AppEnvironment.LOCAL.isStructuredLogging.shouldBeFalse()
                AppEnvironment.STAGING.isStructuredLogging.shouldBeTrue()
                AppEnvironment.PRODUCTION.isStructuredLogging.shouldBeTrue()

                shouldThrow<IllegalArgumentException> {
                    AppEnvironment.fromString("unknown")
                }
            }

            it("supports Turso and Postgres database configs and Redis/InMemory cache configs") {
                val turso =
                    DatabaseEngineConfig.Turso(
                        primaryUrl = "libsql://miscompras-dev.turso.io",
                        authToken = "token",
                        embeddedReplicaPath = "./local.db",
                        syncIntervalSeconds = 60L,
                        readReplicaUrls = listOf("libsql://replica-1.turso.io"),
                    )
                turso.engineName shouldBe "turso"
                turso.readReplicaUrls.size shouldBe 1

                val postgres =
                    DatabaseEngineConfig.Postgres(
                        primaryUrl = "jdbc:postgresql://localhost:5432/miscompras",
                        user = "postgres",
                        password = "secret",
                    )
                postgres.engineName shouldBe "postgres"
                postgres.maxPoolSize shouldBe 10

                val redis = CacheEngineConfig.Redis("redis://localhost:6379")
                redis.engineName shouldBe "redis"

                val inMemory = CacheEngineConfig.InMemory()
                inMemory.engineName shouldBe "in-memory"
                inMemory.maxEntries shouldBe 10_000

                val config =
                    AppConfig(
                        environment = AppEnvironment.LOCAL,
                        port = 8080,
                        logLevel = "INFO",
                        database = turso,
                        cache = inMemory,
                        jwt = JwtConfig("a".repeat(32), "issuer", "audience"),
                        cors = CorsConfig(listOf("http://localhost:3000")),
                        rateLimit = RateLimitConfig(120),
                    )
                config.jwt.realm shouldBe "miscompras-api"
                config.rateLimit.authRequestsPerMinute shouldBe 20

                val validationEx = ConfigValidationException(listOf("Missing DATABASE_URL", "Invalid PORT"))
                validationEx.message shouldContain "Missing DATABASE_URL"
                validationEx.message shouldContain "Invalid PORT"
            }
        }

        describe("persistence, cache, realtime, and security contracts") {
            it("models migration reports and transaction routing") {
                val report = MigrationReport(engine = "turso", migrationsApplied = 2, currentSchemaVersion = "2")
                report.engine shouldBe "turso"
                report.migrationsApplied shouldBe 2

                TransactionMode.ReadWrite shouldBe TransactionMode.ReadWrite
                TransactionMode.ReadOnlyReplica().allowStaleReads.shouldBeTrue()
                TransactionIsolation.entries.size shouldBe 4
            }

            it("validates CacheEntryOptions and default CacheStore overload") {
                val options = CacheEntryOptions(ttl = 30.seconds)
                options.overwriteExisting.shouldBeTrue()

                shouldThrow<IllegalArgumentException> {
                    CacheEntryOptions(ttl = Duration.ZERO)
                }

                var capturedTtl: Duration? = null
                val store =
                    object : CacheStore {
                        override val componentName: String = "in-memory"

                        override suspend fun get(key: String): String? = null

                        override suspend fun set(
                            key: String,
                            value: String,
                            ttl: Duration,
                        ) {
                            capturedTtl = ttl
                        }

                        override suspend fun delete(key: String): Boolean = false

                        override suspend fun ping(): Boolean = true

                        override suspend fun checkHealth(): ComponentHealth = ComponentHealth(componentName, HealthStatus.Healthy)

                        override fun close() = Unit
                    }

                store.set("k", "v", options)
                capturedTtl shouldBe 30.seconds
            }

            it("builds typed BroadcastChannel keys and validates security payloads") {
                BroadcastChannel.Room("room-42").key shouldBe "room:room-42:events"
                BroadcastChannel.System.key shouldBe "system:events"

                shouldThrow<IllegalArgumentException> {
                    BroadcastChannel.Room("  ")
                }

                val principal =
                    AuthenticatedPrincipalPayload(
                        userId = "user-1",
                        tokenId = "jti-1",
                        issuedAtEpochSeconds = 1_700_000_000L,
                        expiresAtEpochSeconds = 1_700_003_600L,
                    )
                val valid = TokenVerificationResult.Valid(principal)
                valid.principal.userId shouldBe "user-1"
                valid.principal.subject shouldBe "user-1"
                valid.principal.tokenId shouldBe "jti-1"
                valid.principal.tokenType shouldBe AuthenticatedPrincipalPayload.TOKEN_TYPE_ACCESS
                TokenVerificationResult.Expired().reason shouldContain "expired"
                TokenVerificationResult.Expired().error.errorCode shouldBe ApiErrorCode.UNAUTHORIZED
                TokenVerificationResult.Invalid().reason shouldContain "invalid"
                TokenVerificationResult.Invalid().error.errorCode shouldBe ApiErrorCode.UNAUTHORIZED

                shouldThrow<IllegalArgumentException> {
                    AuthenticatedPrincipalPayload(userId = "", tokenId = "jti-1")
                }
                shouldThrow<IllegalArgumentException> {
                    AuthenticatedPrincipalPayload(userId = "user-1", tokenId = " ")
                }
                shouldThrow<IllegalArgumentException> {
                    AuthenticatedPrincipalPayload(userId = "user-1", tokenId = "jti-1", tokenType = "")
                }
            }
        }
    })
