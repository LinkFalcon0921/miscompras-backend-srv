package com.miscompras.backend.infrastructure.health

import com.miscompras.backend.contracts.health.AggregatedHealthReport
import com.miscompras.backend.contracts.health.HealthCheckPort
import com.miscompras.backend.contracts.health.HealthCheckable
import com.miscompras.backend.contracts.health.HealthStatus

/**
 * Default [HealthCheckPort] aggregating readiness across all registered [HealthCheckable] ports.
 */
class DefaultHealthCheckPort(
    private val checkables: List<HealthCheckable>,
) : HealthCheckPort {
    override suspend fun checkReadiness(): AggregatedHealthReport {
        val results = checkables.map { it.checkHealth() }
        val overallStatus =
            when {
                results.any { it.status is HealthStatus.Unhealthy } ->
                    HealthStatus.Unhealthy("One or more required dependencies are unhealthy.")

                results.any { it.status is HealthStatus.Degraded } ->
                    HealthStatus.Degraded("One or more dependencies are degraded.")

                else -> HealthStatus.Healthy
            }
        return AggregatedHealthReport(status = overallStatus, components = results)
    }
}
