package com.miscompras.backend.contracts.health

/**
 * Health state reported by any infrastructure or platform component.
 */
sealed interface HealthStatus {
    val label: String

    data object Healthy : HealthStatus {
        override val label: String = "UP"
    }

    data class Degraded(
        val reason: String,
    ) : HealthStatus {
        override val label: String = "DEGRADED"
    }

    data class Unhealthy(
        val reason: String,
    ) : HealthStatus {
        override val label: String = "DOWN"
    }

    val isOperational: Boolean
        get() = this is Healthy || this is Degraded
}

/**
 * Structured snapshot returned by a [HealthCheckable] component.
 */
data class ComponentHealth(
    val component: String,
    val status: HealthStatus,
    val latencyMs: Long? = null,
) {
    val isHealthy: Boolean
        get() = status is HealthStatus.Healthy
}

/**
 * Segregated readiness/health port implemented by persistence, cache, and realtime adapters.
 */
interface HealthCheckable {
    val componentName: String

    suspend fun checkHealth(): ComponentHealth

    suspend fun isHealthy(): Boolean = checkHealth().isHealthy
}

/**
 * Aggregated readiness snapshot across all registered [HealthCheckable] components.
 */
data class AggregatedHealthReport(
    val status: HealthStatus,
    val components: List<ComponentHealth>,
) {
    val isReady: Boolean
        get() = status is HealthStatus.Healthy
}

/**
 * Port for `/health/live` and `/health/ready` probes decoupling HTTP routes from vendor names.
 */
interface HealthCheckPort {
    fun checkLiveness(): HealthStatus = HealthStatus.Healthy

    suspend fun checkReadiness(): AggregatedHealthReport
}
