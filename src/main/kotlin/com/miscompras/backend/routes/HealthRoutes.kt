package com.miscompras.backend.routes

import com.miscompras.backend.infrastructure.cache.CacheStore
import com.miscompras.backend.infrastructure.db.DatabaseFactory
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
    val postgres: String,
    val redis: String,
)

@Serializable
data class ReadinessResponse(
    val status: String,
    val dependencies: ReadinessDependencies,
)

fun Route.healthRoutes(
    databaseFactory: DatabaseFactory,
    cacheStore: CacheStore,
) {
    get("/health/live") {
        call.respond(HttpStatusCode.OK, LivenessResponse(status = "UP"))
    }

    get("/health/ready") {
        val dbUp = databaseFactory.isHealthy()
        val redisUp = cacheStore.ping()
        val overallUp = dbUp && redisUp

        val statusCode = if (overallUp) HttpStatusCode.OK else HttpStatusCode.ServiceUnavailable
        call.respond(
            status = statusCode,
            message =
                ReadinessResponse(
                    status = if (overallUp) "UP" else "DOWN",
                    dependencies =
                        ReadinessDependencies(
                            postgres = if (dbUp) "UP" else "DOWN",
                            redis = if (redisUp) "UP" else "DOWN",
                        ),
                ),
        )
    }
}
