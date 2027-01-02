package com.miscompras.backend.infrastructure.health

import com.miscompras.backend.contracts.common.ClockProvider
import com.miscompras.backend.contracts.health.AggregatedHealthReport
import com.miscompras.backend.contracts.health.ComponentHealth
import com.miscompras.backend.contracts.health.HealthCheckPort
import com.miscompras.backend.contracts.health.HealthStatus
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe

class DefaultCachingHealthCheckPortSpec :
    DescribeSpec({
        fun healthyReport(latencyMs: Long = 1L): AggregatedHealthReport =
            AggregatedHealthReport(
                status = HealthStatus.Healthy,
                components =
                    listOf(
                        ComponentHealth(component = "postgresql", status = HealthStatus.Healthy, latencyMs = latencyMs),
                        ComponentHealth(component = "valkey-cache", status = HealthStatus.Healthy, latencyMs = 0L),
                    ),
            )

        fun unhealthyReport(): AggregatedHealthReport =
            AggregatedHealthReport(
                status = HealthStatus.Unhealthy("Valkey down"),
                components =
                    listOf(
                        ComponentHealth(component = "postgresql", status = HealthStatus.Healthy, latencyMs = 1L),
                        ComponentHealth(component = "valkey-cache", status = HealthStatus.Unhealthy("Valkey down"), latencyMs = 5L),
                    ),
            )

        describe("DefaultCachingHealthCheckPort") {
            it("caches healthy readiness reports for 1 hour (3_600_000 ms) by default and refreshes after expiry") {
                var nowMs = 1_000_000L
                var calls = 0
                val clock =
                    object : ClockProvider {
                        override fun nowEpochMillis(): Long = nowMs

                        override fun nowIsoUtc(): String = "2027-01-02T00:00:00Z"
                    }
                val delegate =
                    object : HealthCheckPort {
                        override suspend fun checkReadiness(): AggregatedHealthReport {
                            calls++
                            return healthyReport(latencyMs = calls.toLong())
                        }
                    }
                val port =
                    DefaultCachingHealthCheckPort(
                        delegate = delegate,
                        clockProvider = clock,
                        isCacheEnabled = { true },
                        ttlMsProvider = { DefaultCachingHealthCheckPort.DEFAULT_TTL_MS },
                    )

                DefaultCachingHealthCheckPort.DEFAULT_TTL_MS shouldBe 3_600_000L

                val first = port.checkReadiness()
                calls shouldBe 1
                first.components.first().latencyMs shouldBe 1L

                // Still within 1 hour -> cache hit
                nowMs += 3_599_999L
                val second = port.checkReadiness()
                calls shouldBe 1
                second.components.first().latencyMs shouldBe 1L

                // Exactly 1 hour elapsed -> cache miss & refresh
                nowMs += 1L
                val third = port.checkReadiness()
                calls shouldBe 2
                third.components.first().latencyMs shouldBe 2L
            }

            it("bypasses and clears cache when flag disables caching or TTL is reduced to 0") {
                var nowMs = 1_000_000L
                var calls = 0
                var enabled = true
                var ttlMs = 3_600_000L
                val clock =
                    object : ClockProvider {
                        override fun nowEpochMillis(): Long = nowMs

                        override fun nowIsoUtc(): String = "2027-01-02T00:00:00Z"
                    }
                val delegate =
                    object : HealthCheckPort {
                        override suspend fun checkReadiness(): AggregatedHealthReport {
                            calls++
                            return healthyReport(latencyMs = calls.toLong())
                        }
                    }
                val port =
                    DefaultCachingHealthCheckPort(
                        delegate = delegate,
                        clockProvider = clock,
                        isCacheEnabled = { enabled },
                        ttlMsProvider = { ttlMs },
                    )

                port.checkReadiness()
                calls shouldBe 1

                enabled = false
                port.checkReadiness()
                calls shouldBe 2

                // Re-enabled after being cleared -> recomputes fresh snapshot
                enabled = true
                port.checkReadiness()
                calls shouldBe 3

                // Dynamic TTL = 0 -> bypasses cache
                ttlMs = 0L
                port.checkReadiness()
                calls shouldBe 4
            }

            it("never caches unhealthy reports so recovery is observed immediately") {
                var calls = 0
                val clock =
                    object : ClockProvider {
                        override fun nowEpochMillis(): Long = 1_000_000L

                        override fun nowIsoUtc(): String = "2027-01-02T00:00:00Z"
                    }
                val delegate =
                    object : HealthCheckPort {
                        override suspend fun checkReadiness(): AggregatedHealthReport {
                            calls++
                            return if (calls == 1) unhealthyReport() else healthyReport()
                        }
                    }
                val port =
                    DefaultCachingHealthCheckPort(
                        delegate = delegate,
                        clockProvider = clock,
                        isCacheEnabled = { true },
                        ttlMsProvider = { 3_600_000L },
                    )

                port.checkReadiness().status shouldBe HealthStatus.Unhealthy("Valkey down")
                calls shouldBe 1

                port.checkReadiness().status shouldBe HealthStatus.Healthy
                calls shouldBe 2

                // Now healthy -> cached
                port.checkReadiness().status shouldBe HealthStatus.Healthy
                calls shouldBe 2
            }
        }
    })
