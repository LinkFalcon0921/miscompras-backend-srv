package com.miscompras.backend.routes

import com.miscompras.backend.contracts.cache.CacheStore
import com.miscompras.backend.contracts.persistence.DatabaseLifecycle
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
    databaseLifecycle: DatabaseLifecycle,
    cacheStore: CacheStore,
) {
    get("/health/live") {
        call.respond(HttpStatusCode.OK, LivenessResponse(status = "UP"))
    }

    get("/health/ready") {
        val dbHealth = databaseLifecycle.checkHealth()
        val cacheHealth = cacheStore.checkHealth()
        val overallUp = dbHealth.isHealthy && cacheHealth.isHealthy

        val statusCode = if (overallUp) HttpStatusCode.OK else HttpStatusCode.ServiceUnavailable
        call.respond(
            status = statusCode,
            message =
                ReadinessResponse(
                    status = if (overallUp) "UP" else "DOWN",
                    dependencies =
                        ReadinessDependencies(
                            database = dbHealth.status.label,
                            cache = cacheHealth.status.label,
                        ),
                ),
        )
    }
}
