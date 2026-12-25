package com.miscompras.backend.routes

import com.miscompras.backend.contracts.config.AppConfig
import com.miscompras.backend.contracts.config.FeatureFlagProvider
import com.miscompras.backend.plugins.RateLimitNames
import com.miscompras.core.contracts.ApiRoutes
import com.miscompras.core.models.BootstrapConfigDto
import io.ktor.http.HttpStatusCode
import io.ktor.server.plugins.ratelimit.rateLimit
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get

/**
 * Exposes `GET /v1/bootstrap/config` (`ApiRoutes.BOOTSTRAP_CONFIG`) returning client-safe
 * feature flags and active operational quotas loaded from `.properties` / environment variables.
 */
fun Route.bootstrapRoutes(
    appConfig: AppConfig,
    featureFlagProvider: FeatureFlagProvider,
) {
    rateLimit(RateLimitNames.PUBLIC_BOOTSTRAP) {
        get(ApiRoutes.BOOTSTRAP_CONFIG) {
            val dto =
                BootstrapConfigDto(
                    featureFlags = featureFlagProvider.toCoreFeatureFlagsConfig(),
                    routingConfig =
                        mapOf(
                            "service_version" to appConfig.versionInfo.serviceVersion,
                            "core_version" to appConfig.versionInfo.coreVersion,
                            "environment" to appConfig.environment.value,
                        ),
                    quotas =
                        mapOf(
                            "e2ee_max_payload_bytes" to appConfig.envelopePolicy.maxPayloadBytes.toLong(),
                            "media_max_blob_bytes" to appConfig.envelopePolicy.maxMediaBlobBytes,
                            "pagination_default_page_size" to appConfig.pagination.defaultPageSize.toLong(),
                            "pagination_max_page_size" to appConfig.pagination.maxPageSize.toLong(),
                            "pagination_max_offline_mutations_batch" to appConfig.pagination.maxOfflineMutationsBatch.toLong(),
                        ),
                    moderationRulesVersion = 1,
                    ttlSeconds = 300L,
                )
            call.respond(HttpStatusCode.OK, dto)
        }
    }
}
