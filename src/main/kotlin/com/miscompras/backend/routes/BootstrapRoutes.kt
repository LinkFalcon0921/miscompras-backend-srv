package com.miscompras.backend.routes

import com.miscompras.backend.contracts.config.AppConfig
import com.miscompras.backend.contracts.config.FeatureFlagProvider
import com.miscompras.backend.flags.DefaultEnvEnvironmentKeyMapper
import com.miscompras.backend.flags.EnvEnvironmentKeyMapper
import com.miscompras.backend.plugins.RateLimitNames
import com.miscompras.backend.plugins.rateLimit
import com.miscompras.core.contracts.ApiRoutes
import com.miscompras.core.contracts.flags.FeatureFlagEvaluator
import com.miscompras.core.contracts.flags.FlagAccessError
import com.miscompras.core.contracts.flags.FlagAccessException
import com.miscompras.core.models.BootstrapConfigDto
import com.miscompras.core.models.FlagEvaluationContext
import com.miscompras.core.models.FlagPlatform
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import java.security.MessageDigest

private const val PLATFORM_QUERY_PARAM = "platform"
private const val PLATFORM_HEADER = "X-Flag-Platform"
private const val BACKEND_BOOTSTRAP_SECRET_HEADER = "X-Backend-Bootstrap-Secret"

/**
 * Exposes `GET /v1/bootstrap/config` (`ApiRoutes.BOOTSTRAP_CONFIG`) returning client-safe
 * feature flags, additive `flagSnapshot`, and active operational quotas loaded from
 * `.properties` / environment variables.
 *
 * Platform filtering:
 * - Defaults safely to [FlagPlatform.MOBILE], exposing only bootstrap-safe flags.
 * - Requesting [FlagPlatform.BACKEND] requires a valid `X-Backend-Bootstrap-Secret` header
 *   matching `AppConfig.backendBootstrapSecret` in constant time; otherwise throws
 *   [FlagAccessException] (`Unauthorized` -> `401`).
 */
fun Route.bootstrapRoutes(
    appConfig: AppConfig,
    featureFlagProvider: FeatureFlagProvider,
    featureFlagEvaluator: FeatureFlagEvaluator? = null,
    environmentKeyMapper: EnvEnvironmentKeyMapper = DefaultEnvEnvironmentKeyMapper(),
) {
    rateLimit(RateLimitNames.PUBLIC_BOOTSTRAP) {
        get(ApiRoutes.BOOTSTRAP_CONFIG) {
            val rawPlatform =
                call.request.queryParameters[PLATFORM_QUERY_PARAM]
                    ?: call.request.headers[PLATFORM_HEADER]
            val requestedPlatform = resolvePlatform(rawPlatform)

            if (requestedPlatform == FlagPlatform.BACKEND) {
                verifyBackendSecretOrThrow(
                    expectedSecret = appConfig.backendBootstrapSecret,
                    providedSecret = call.request.headers[BACKEND_BOOTSTRAP_SECRET_HEADER],
                )
            }

            val flagSnapshot =
                featureFlagEvaluator?.evaluateSnapshot(
                    FlagEvaluationContext(
                        platform = requestedPlatform,
                        environment = environmentKeyMapper.toFlagEnvironment(appConfig.environment),
                    ),
                )

            @Suppress("DEPRECATION")
            val legacyFeatureFlags = featureFlagProvider.toCoreFeatureFlagsConfig()
            val dto =
                BootstrapConfigDto(
                    featureFlags = legacyFeatureFlags,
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
                    flagSnapshot = flagSnapshot,
                )
            call.respond(HttpStatusCode.OK, dto)
        }
    }
}

private fun resolvePlatform(rawPlatform: String?): FlagPlatform {
    val normalized = rawPlatform?.trim().orEmpty()
    if (normalized.isEmpty()) return FlagPlatform.MOBILE
    return when (normalized.uppercase()) {
        "MOBILE" -> FlagPlatform.MOBILE
        "BACKEND" -> FlagPlatform.BACKEND
        else ->
            throw FlagAccessException(
                FlagAccessError.Ineligible(
                    safeMessage = "Unsupported flag platform requested.",
                ),
            )
    }
}

private fun verifyBackendSecretOrThrow(
    expectedSecret: String?,
    providedSecret: String?,
) {
    val expected = expectedSecret?.trim().orEmpty()
    val provided = providedSecret?.trim().orEmpty()
    val valid =
        expected.isNotEmpty() &&
            provided.isNotEmpty() &&
            MessageDigest.isEqual(
                expected.toByteArray(Charsets.UTF_8),
                provided.toByteArray(Charsets.UTF_8),
            )
    if (!valid) {
        throw FlagAccessException(
            FlagAccessError.Unauthorized(
                safeMessage = "Backend bootstrap access requires valid credentials.",
            ),
        )
    }
}
