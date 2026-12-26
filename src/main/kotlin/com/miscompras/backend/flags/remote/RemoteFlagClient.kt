package com.miscompras.backend.flags.remote

import com.miscompras.backend.contracts.config.FeatureFlagRuntimeConfig
import com.miscompras.backend.flags.EnvBootstrapFlagProviderLink
import com.miscompras.core.contracts.flags.FlagAccessError
import com.miscompras.core.contracts.flags.FlagAccessException
import com.miscompras.core.contracts.flags.FlagValueParser
import com.miscompras.core.models.CoreJson
import com.miscompras.core.models.FlagEntry
import com.miscompras.core.models.FlagEvaluationContext
import com.miscompras.core.models.FlagPlatform
import com.miscompras.core.models.FlagSnapshot
import com.miscompras.core.models.FlagValue
import com.miscompras.core.models.FlagValueType
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.HttpTimeoutException
import java.time.Duration

/**
 * Server-only HTTP transport port fetching remote feature flag snapshots from an external
 * runtime manager (e.g., Unleash Client/Frontend/Edge API).
 */
interface RemoteFlagClient {
    /**
     * Fetches a [FlagSnapshot] for [context] and external [environmentKey].
     *
     * @throws FlagAccessException mapped to [FlagAccessError.Unauthorized], [FlagAccessError.Timeout],
     * [FlagAccessError.Offline], or [FlagAccessError.ProviderUnavailable].
     */
    fun fetchSnapshot(
        context: FlagEvaluationContext,
        environmentKey: String,
    ): FlagSnapshot
}

/**
 * Default zero-SDK HTTP [RemoteFlagClient] targeting Unleash Client API (`/api/client/features`)
 * and Unleash Frontend/Edge API (`/api/frontend`) via JDK [HttpClient].
 *
 * Security invariants:
 * - Never sends secrets, `EncryptedEnvelope`, or database URLs in headers or query params.
 * - Filters [FlagPlatform.MOBILE] snapshots through [EnvBootstrapFlagProviderLink.PUBLIC_BOOTSTRAP_ALLOWLIST]
 *   and strips any prohibited keys/values unconditionally.
 */
class DefaultUnleashHttpFlagClient(
    private val config: FeatureFlagRuntimeConfig,
    private val flagValueParser: FlagValueParser,
    private val httpClient: HttpClient =
        HttpClient
            .newBuilder()
            .connectTimeout(Duration.ofMillis(config.remoteConnectTimeoutMs))
            .build(),
    private val extraPublicKeys: Set<String> = emptySet(),
) : RemoteFlagClient {
    private val publicAllowlist: Set<String> =
        EnvBootstrapFlagProviderLink.PUBLIC_BOOTSTRAP_ALLOWLIST +
            extraPublicKeys
                .map { it.trim().lowercase() }
                .filter { it.isNotEmpty() && !EnvBootstrapFlagProviderLink.isProhibitedKey(it) }

    override fun fetchSnapshot(
        context: FlagEvaluationContext,
        environmentKey: String,
    ): FlagSnapshot {
        val apiUrl =
            config.remoteApiUrl?.takeIf { it.isNotBlank() }
                ?: throw FlagAccessException(FlagAccessError.ProviderUnavailable())
        val apiToken =
            config.remoteApiToken?.takeIf { it.isNotBlank() }
                ?: throw FlagAccessException(FlagAccessError.Unauthorized())

        val request =
            HttpRequest
                .newBuilder()
                .uri(URI.create(apiUrl))
                .timeout(Duration.ofMillis(config.remoteRequestTimeoutMs))
                .header("Accept", "application/json")
                .header("Authorization", apiToken)
                .header("UNLEASH-APPNAME", config.remoteAppName)
                .header("X-Unleash-Environment", environmentKey)
                .GET()
                .build()

        val response =
            try {
                httpClient.send(request, HttpResponse.BodyHandlers.ofString())
            } catch (ex: HttpTimeoutException) {
                throw FlagAccessException(
                    FlagAccessError.Timeout(retryAfterSeconds = DEFAULT_RETRY_AFTER_SECONDS),
                    cause = ex,
                )
            } catch (ex: IOException) {
                throw FlagAccessException(
                    FlagAccessError.Offline(retryAfterSeconds = DEFAULT_RETRY_AFTER_SECONDS),
                    cause = ex,
                )
            } catch (ex: InterruptedException) {
                Thread.currentThread().interrupt()
                throw FlagAccessException(
                    FlagAccessError.Timeout(retryAfterSeconds = DEFAULT_RETRY_AFTER_SECONDS),
                    cause = ex,
                )
            }

        val retryAfter =
            response
                .headers()
                .firstValue("Retry-After")
                .orElse(null)
                ?.trim()
                ?.toLongOrNull()
                ?.coerceAtLeast(1L)

        when (response.statusCode()) {
            in 200..299 -> return parseUnleashPayload(response.body(), context)

            401, 403 ->
                throw FlagAccessException(
                    FlagAccessError.Unauthorized(
                        safeMessage = "Remote feature flag provider rejected server credentials.",
                    ),
                )

            408, 504 ->
                throw FlagAccessException(
                    FlagAccessError.Timeout(retryAfterSeconds = retryAfter ?: DEFAULT_RETRY_AFTER_SECONDS),
                )

            else ->
                throw FlagAccessException(
                    FlagAccessError.ProviderUnavailable(
                        retryAfterSeconds = retryAfter ?: DEFAULT_RETRY_AFTER_SECONDS,
                    ),
                )
        }
    }

    internal fun parseUnleashPayload(
        rawBody: String,
        context: FlagEvaluationContext,
    ): FlagSnapshot {
        val root =
            runCatching { CoreJson.parseToJsonElement(rawBody).jsonObject }.getOrElse { ex ->
                throw FlagAccessException(
                    FlagAccessError.ProviderUnavailable(
                        safeMessage = "Remote feature flag provider returned malformed payload.",
                    ),
                    cause = ex,
                )
            }

        val rawItems: JsonArray =
            when {
                root["toggles"] is JsonArray -> root["toggles"]!!.jsonArray
                root["features"] is JsonArray -> root["features"]!!.jsonArray
                else -> JsonArray(emptyList())
            }

        val entries = linkedMapOf<String, FlagEntry>()
        for (element in rawItems) {
            val obj = element as? JsonObject ?: continue
            val rawName =
                obj["name"]
                    ?.jsonPrimitive
                    ?.content
                    ?.trim()
                    ?.lowercase()
                    .orEmpty()
            if (rawName.isEmpty() || EnvBootstrapFlagProviderLink.isProhibitedKey(rawName)) {
                continue
            }
            if (context.platform == FlagPlatform.MOBILE && rawName !in publicAllowlist) {
                continue
            }
            val entry = extractFlagEntry(obj) ?: continue
            entries[rawName] = entry
        }

        val sorted = entries.toSortedMap()
        return FlagSnapshot(
            environment = context.environment,
            platform = context.platform,
            revision = EnvBootstrapFlagProviderLink.computeDeterministicRevision(sorted, prefix = SOURCE_NAME),
            flags = sorted,
            source = SOURCE_NAME,
        )
    }

    private fun extractFlagEntry(obj: JsonObject): FlagEntry? {
        val enabled = (obj["enabled"] as? JsonPrimitive)?.booleanOrNull ?: false
        val variantObj = obj["variant"] as? JsonObject
        val variantEnabled = (variantObj?.get("enabled") as? JsonPrimitive)?.booleanOrNull ?: false
        val payloadObj = if (enabled && variantEnabled && variantObj != null) variantObj["payload"] as? JsonObject else null

        if (payloadObj != null) {
            val payloadType =
                payloadObj["type"]
                    ?.jsonPrimitive
                    ?.content
                    ?.trim()
                    ?.lowercase()
                    .orEmpty()
            val payloadValue = payloadObj["value"]?.jsonPrimitive?.content.orEmpty()
            if (EnvBootstrapFlagProviderLink.isProhibitedValue(payloadValue)) {
                return null
            }
            return when (payloadType) {
                "json" -> flagValueParser.parse(payloadValue, FlagValueType.JSON, SOURCE_NAME)
                "number", "long", "int" -> flagValueParser.parse(payloadValue, FlagValueType.LONG, SOURCE_NAME)
                "boolean" -> flagValueParser.parse(payloadValue, FlagValueType.BOOLEAN, SOURCE_NAME)
                "string" -> flagValueParser.parse(payloadValue, FlagValueType.STRING, SOURCE_NAME)
                else -> FlagEntry.Resolved(FlagValue.BooleanValue(enabled))
            }
        }

        return FlagEntry.Resolved(FlagValue.BooleanValue(enabled))
    }

    companion object {
        const val SOURCE_NAME: String = "unleash"
        private const val DEFAULT_RETRY_AFTER_SECONDS: Long = 10L
    }
}
