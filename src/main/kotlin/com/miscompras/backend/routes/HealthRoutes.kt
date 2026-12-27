package com.miscompras.backend.routes

import com.miscompras.backend.contracts.health.HealthCheckPort
import com.miscompras.backend.contracts.health.HealthStatus
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import kotlinx.serialization.Serializable

@Serializable
data class LivenessResponse(
    val status: String,
)

@Serializable
data class ReadinessDependencies(
    val database: String,
    val cache: String,
)

@Serializable
data class ReadinessResponse(
    val status: String,
    val dependencies: ReadinessDependencies,
)

fun Route.healthRoutes(
    healthCheckPort: HealthCheckPort,
    redisEnabled: Boolean = true,
) {
    get("/health/live") {
        call.respond(HttpStatusCode.OK, LivenessResponse(status = "UP"))
    }

    get("/health/ready") {
        val report = healthCheckPort.checkReadiness()
        val dbHealth = report.components.firstOrNull { !it.component.contains("cache", ignoreCase = true) }
        val cacheHealth = report.components.firstOrNull { it.component.contains("cache", ignoreCase = true) }

        val dbHealthy = dbHealth?.isHealthy ?: (report.status is HealthStatus.Healthy)
        val cacheHealthy = if (redisEnabled) (cacheHealth?.isHealthy ?: true) else true
        val overallUp = dbHealthy && cacheHealthy

        val statusCode = if (overallUp) HttpStatusCode.OK else HttpStatusCode.ServiceUnavailable
        call.respond(
            status = statusCode,
            message =
                ReadinessResponse(
                    status = if (overallUp) "UP" else "DOWN",
                    dependencies =
                        ReadinessDependencies(
                            database = dbHealth?.status?.label ?: report.status.label,
                            cache = if (redisEnabled) (cacheHealth?.status?.label ?: "UP") else "disabled",
                        ),
                ),
        )
    }
}
