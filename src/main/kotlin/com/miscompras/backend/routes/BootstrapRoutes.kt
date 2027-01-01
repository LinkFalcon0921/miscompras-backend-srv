package com.miscompras.backend.routes

import com.miscompras.backend.contracts.config.AppConfig
import com.miscompras.backend.contracts.config.FeatureFlagKeys
import com.miscompras.backend.flags.security.BackendBootstrapSecretVerifier
import com.miscompras.backend.flags.toFlagEnvironment
import com.miscompras.backend.plugins.RateLimitNames
import com.miscompras.backend.plugins.rateLimit
import com.miscompras.core.contracts.ApiHeaders
import com.miscompras.core.contracts.ApiQueryParams
import com.miscompras.core.contracts.ApiRoutes
import com.miscompras.core.contracts.flags.FeatureFlagEvaluator
import com.miscompras.core.contracts.flags.FlagAccessError
import com.miscompras.core.contracts.flags.FlagAccessException
import com.miscompras.core.contracts.flags.FlagEnvironmentKeyMapper
import com.miscompras.core.models.BootstrapConfigDto
import com.miscompras.core.models.FeatureFlagsConfig
import com.miscompras.core.models.FlagEntry
import com.miscompras.core.models.FlagEvaluationContext
import com.miscompras.core.models.FlagPlatform
import com.miscompras.core.models.FlagSnapshot
import com.miscompras.core.models.FlagValue
import com.miscompras.core.models.InviteDurationPreset
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get

/**
 * Exposes `GET /v1/bootstrap/config` (`ApiRoutes.BOOTSTRAP_CONFIG`) returning client-safe
 * feature flags, additive `flagSnapshot`, and active operational quotas loaded from
 * `.properties` / environment variables (or remote runtime provider chain).
 *
 * Platform filtering:
 * - Reads `ApiQueryParams.PLATFORM` (`"platform"`) or `ApiHeaders.FLAG_PLATFORM` (`"X-Flag-Platform"`),
 *   defaulting safely to [FlagPlatform.MOBILE].
 * - Requesting [FlagPlatform.BACKEND] requires a valid `ApiHeaders.BACKEND_BOOTSTRAP_SECRET`
 *   verified in constant time by [BackendBootstrapSecretVerifier] (supporting multi-token rotation).
 */
fun Route.bootstrapRoutes(
    appConfig: AppConfig,
    featureFlagEvaluator: FeatureFlagEvaluator,
    environmentKeyMapper: FlagEnvironmentKeyMapper,
    backendSecretVerifier: BackendBootstrapSecretVerifier,
) {
    rateLimit(RateLimitNames.PUBLIC_BOOTSTRAP) {
        get(ApiRoutes.BOOTSTRAP_CONFIG) {
            val rawPlatform =
                call.request.queryParameters[ApiQueryParams.PLATFORM]
                    ?: call.request.headers[ApiHeaders.FLAG_PLATFORM]
            val requestedPlatform = resolvePlatform(rawPlatform)

            if (requestedPlatform == FlagPlatform.BACKEND) {
                backendSecretVerifier.verifyOrThrow(call.request.headers[ApiHeaders.BACKEND_BOOTSTRAP_SECRET])
            }

            val mappedEnvironment = environmentKeyMapper.toFlagEnvironment(appConfig.environment)
            val flagSnapshot =
                featureFlagEvaluator.evaluateSnapshot(
                    FlagEvaluationContext(
                        platform = requestedPlatform,
                        environment = mappedEnvironment,
                    ),
                )

            val legacyFeatureFlags = projectLegacyFeatureFlagsConfig(flagSnapshot)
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

@Suppress("DEPRECATION")
private fun projectLegacyFeatureFlagsConfig(snapshot: FlagSnapshot): FeatureFlagsConfig {
    fun resolveBoolean(flag: FeatureFlagKeys): Boolean {
        val entry =
            snapshot.flags[flag.name]
                ?: snapshot.flags[flag.name.lowercase()]
                ?: snapshot.flags[flag.propertyKey.lowercase()]
        val resolved = (entry as? FlagEntry.Resolved)?.data as? FlagValue.BooleanValue
        return resolved?.value ?: flag.defaultEnabled
    }

    val publicFlags =
        FeatureFlagKeys
            .clientFlags()
            .associate { flag -> flag.name.lowercase() to resolveBoolean(flag) }

    return FeatureFlagsConfig(
        flagsMap = publicFlags,
        allowedInviteDurations = InviteDurationPreset.DEFAULT_PRESETS,
        keyRotationOnEphemeralExpiry = resolveBoolean(FeatureFlagKeys.KEY_ROTATION_ON_EPHEMERAL_EXPIRY),
    )
}

private fun resolvePlatform(rawPlatform: String?): FlagPlatform {
    if (rawPlatform.isNullOrBlank()) return FlagPlatform.MOBILE
    return FlagPlatform.fromWireOrNull(rawPlatform)
        ?: throw FlagAccessException(
            FlagAccessError.Ineligible(
                safeMessage = "Unsupported flag platform requested.",
            ),
        )
}
