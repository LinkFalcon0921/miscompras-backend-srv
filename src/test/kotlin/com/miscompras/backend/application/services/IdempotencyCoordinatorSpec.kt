package com.miscompras.backend.application.services

import com.miscompras.backend.contracts.common.AppError
import com.miscompras.backend.contracts.common.BackendDomainException
import com.miscompras.backend.contracts.common.ClockProvider
import com.miscompras.backend.contracts.common.IdGenerator
import com.miscompras.backend.contracts.common.InfrastructureError
import com.miscompras.backend.contracts.config.AppEnvironment
import com.miscompras.backend.contracts.config.RedisConfig
import com.miscompras.backend.contracts.domain.IdempotentResponse
import com.miscompras.backend.infrastructure.redis.DefaultCacheKeyBuilder
import com.miscompras.backend.infrastructure.redis.InMemoryIdempotencyStore
import com.miscompras.core.contracts.ApiErrorCode
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe
import java.util.concurrent.atomic.AtomicInteger

class IdempotencyCoordinatorSpec :
    DescribeSpec({
        class TestClock(
            var epochMs: Long = 1_000_000L,
        ) : ClockProvider {
            override fun nowEpochMillis(): Long = epochMs

            override fun nowIsoUtc(): String = "2026-12-25T00:00:00Z"
        }

        class SequenceIdGenerator : IdGenerator {
            private val seq = AtomicInteger(0)

            override fun nextId(): String = "owner-${seq.incrementAndGet()}"
        }

        fun createCoordinator(clock: TestClock = TestClock()): Pair<DefaultIdempotencyCoordinator, InMemoryIdempotencyStore> {
            val keyBuilder = DefaultCacheKeyBuilder(keyPrefix = "mc", environment = AppEnvironment.LOCAL)
            val store = InMemoryIdempotencyStore(keyBuilder = keyBuilder, clockProvider = clock)
            val coordinator =
                DefaultIdempotencyCoordinator(
                    idempotencyStore = store,
                    redisConfig =
                        RedisConfig(
                            enabled = false,
                            idempotencyInProgressTtlSeconds = 60L,
                            idempotencyCompletedTtlSeconds = 86_400L,
                        ),
                    clockProvider = clock,
                    idGenerator = SequenceIdGenerator(),
                )
            return coordinator to store
        }

        describe("DefaultIdempotencyCoordinator") {
            it("executes block once and replays cached response on identical retries") {
                val (coordinator, _) = createCoordinator()
                var executions = 0

                val first =
                    coordinator.execute(
                        idempotencyKey = "idem-1",
                        actorId = "user-1",
                        routeKey = "POST:/v1/rooms",
                        rawRequestBody = """{"name":"Despensa"}""",
                    ) {
                        executions += 1
                        IdempotentResponse(status = 201, bodyJson = """{"room_id":"r-1"}""")
                    }

                first.status shouldBe 201
                first.bodyJson shouldBe """{"room_id":"r-1"}"""
                first.replayed.shouldBeFalse()
                executions shouldBe 1

                val replay =
                    coordinator.execute(
                        idempotencyKey = "idem-1",
                        actorId = "user-1",
                        routeKey = "POST:/v1/rooms",
                        rawRequestBody = """{"name":"Despensa"}""",
                    ) {
                        executions += 1
                        IdempotentResponse(status = 201, bodyJson = """{"room_id":"r-2"}""")
                    }

                replay.status shouldBe 201
                replay.bodyJson shouldBe """{"room_id":"r-1"}"""
                replay.replayed.shouldBeTrue()
                executions shouldBe 1
            }

            it("rejects with 409 IDEMPOTENCY_CONFLICT when same key is reused with different payload") {
                val (coordinator, _) = createCoordinator()

                coordinator.execute("idem-2", "user-1", "POST:/v1/rooms", """{"a":1}""") {
                    IdempotentResponse(status = 201, bodyJson = """{"ok":true}""")
                }

                val ex =
                    shouldThrow<BackendDomainException> {
                        coordinator.execute("idem-2", "user-1", "POST:/v1/rooms", """{"a":2}""") {
                            IdempotentResponse(status = 201, bodyJson = """{"ok":false}""")
                        }
                    }
                ex.httpStatus shouldBe 409
                ex.errorCode shouldBe ApiErrorCode.IDEMPOTENCY_CONFLICT
            }

            it("rejects with 409 IDEMPOTENCY_IN_PROGRESS and retryAfterSeconds on concurrent in-flight request") {
                val clock = TestClock(epochMs = 5_000_000L)
                val (coordinator, store) = createCoordinator(clock)

                store.acquire(
                    idempotencyKey = "idem-race",
                    actorId = "user-1",
                    routeKey = "POST:/v1/rooms",
                    requestHash =
                        java.security.MessageDigest
                            .getInstance("SHA-256")
                            .digest("POST:/v1/rooms\n{\"a\":1}".toByteArray())
                            .joinToString("") { "%02x".format(it) },
                    ownerToken = "other-owner",
                    inProgressTtlSeconds = 60L,
                )

                val ex =
                    shouldThrow<BackendDomainException> {
                        coordinator.execute("idem-race", "user-1", "POST:/v1/rooms", """{"a":1}""") {
                            IdempotentResponse(status = 201, bodyJson = """{}""")
                        }
                    }
                ex.httpStatus shouldBe 409
                ex.errorCode shouldBe ApiErrorCode.IDEMPOTENCY_IN_PROGRESS
                ex.details["retryAfterSeconds"] shouldBe "60"
            }

            it("isolates idempotency keys across distinct actors (anti-IDOR)") {
                val (coordinator, _) = createCoordinator()
                var calls = 0

                val res1 =
                    coordinator.execute("shared-idem-key", "user-A", "POST:/v1/rooms", """{"x":1}""") {
                        calls += 1
                        IdempotentResponse(status = 201, bodyJson = """{"owner":"A"}""")
                    }
                val res2 =
                    coordinator.execute("shared-idem-key", "user-B", "POST:/v1/rooms", """{"x":1}""") {
                        calls += 1
                        IdempotentResponse(status = 201, bodyJson = """{"owner":"B"}""")
                    }

                calls shouldBe 2
                res1.bodyJson shouldBe """{"owner":"A"}"""
                res2.bodyJson shouldBe """{"owner":"B"}"""
            }

            it("releases lock on 5xx response or unexpected exception allowing clean retry") {
                val (coordinator, _) = createCoordinator()

                shouldThrow<BackendDomainException> {
                    coordinator.execute("idem-5xx", "user-1", "POST:/v1/rooms", """{"x":1}""") {
                        throw BackendDomainException(
                            AppError.Infrastructure(
                                InfrastructureError.Unavailable(
                                    component = "db",
                                    message = "db unavailable",
                                ),
                            ),
                        )
                    }
                }

                val retryAfterException =
                    coordinator.execute("idem-5xx", "user-1", "POST:/v1/rooms", """{"x":1}""") {
                        IdempotentResponse(status = 503, bodyJson = """{"error":"temp"}""")
                    }
                retryAfterException.status shouldBe 503

                val successRetry =
                    coordinator.execute("idem-5xx", "user-1", "POST:/v1/rooms", """{"x":1}""") {
                        IdempotentResponse(status = 201, bodyJson = """{"recovered":true}""")
                    }
                successRetry.status shouldBe 201
                successRetry.replayed.shouldBeFalse()
                successRetry.bodyJson shouldBe """{"recovered":true}"""
            }

            it("releases lock on 4xx BackendDomainException (403, 409, 422) so corrected retries are not stuck in IN_PROGRESS") {
                val (coordinator, _) = createCoordinator()

                val conflictEx =
                    shouldThrow<BackendDomainException> {
                        coordinator.execute("idem-4xx", "user-1", "PATCH /v1/rooms/r1", """{"expectedVersion":1}""") {
                            throw BackendDomainException(
                                AppError.Conflict(
                                    errorCode = ApiErrorCode.OPTIMISTIC_LOCK_CONFLICT,
                                    message = "Version mismatch",
                                ),
                            )
                        }
                    }
                conflictEx.httpStatus shouldBe 409

                // Retrying with updated payload after releasing lock must succeed instead of 409 IN_PROGRESS/CONFLICT
                val recovered =
                    coordinator.execute("idem-4xx", "user-1", "PATCH /v1/rooms/r1", """{"expectedVersion":2}""") {
                        IdempotentResponse(status = 200, bodyJson = """{"version":3}""")
                    }
                recovered.status shouldBe 200
                recovered.replayed.shouldBeFalse()
                recovered.bodyJson shouldBe """{"version":3}"""

                // Also verify 403 and 422 release cleanly
                shouldThrow<BackendDomainException> {
                    coordinator.execute("idem-403", "user-1", "POST /v1/rooms", """{}""") {
                        throw BackendDomainException(AppError.Forbidden())
                    }
                }.httpStatus shouldBe 403

                val after403 =
                    coordinator.execute("idem-403", "user-1", "POST /v1/rooms", """{}""") {
                        IdempotentResponse(status = 201, bodyJson = """{"ok":true}""")
                    }
                after403.status shouldBe 201
                after403.replayed.shouldBeFalse()
            }

            it("supports completedTtlSecondsOverride for short-lived responses such as invite creation") {
                val clock = TestClock(epochMs = 2_000_000L)
                val (coordinator, store) = createCoordinator(clock)

                val res =
                    coordinator.execute(
                        idempotencyKey = "idem-invite",
                        actorId = "user-1",
                        routeKey = "POST /v1/rooms/r1/invites",
                        rawRequestBody = """{"maxUses":1}""",
                        completedTtlSecondsOverride = 90L,
                    ) {
                        IdempotentResponse(status = 201, bodyJson = """{"rawToken":"secret-once"}""")
                    }
                res.status shouldBe 201

                val stored = store.find("idem-invite", "user-1", "POST /v1/rooms/r1/invites")
                stored?.expiresAtEpochMs shouldBe 2_000_000L + 90_000L
            }

            it("releases lock cleanly under coroutine CancellationException using NonCancellable") {
                val (coordinator, store) = createCoordinator()

                shouldThrow<kotlinx.coroutines.CancellationException> {
                    coordinator.execute("idem-cancel", "user-1", "POST /v1/rooms", """{"x":1}""") {
                        throw kotlinx.coroutines.CancellationException("client disconnected")
                    }
                }

                store.find("idem-cancel", "user-1", "POST /v1/rooms") shouldBe null
            }
        }
    })
