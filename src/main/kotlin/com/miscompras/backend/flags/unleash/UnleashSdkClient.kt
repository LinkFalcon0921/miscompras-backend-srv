package com.miscompras.backend.flags.unleash

import com.miscompras.backend.contracts.config.UnleashSdkConfig
import com.miscompras.backend.flags.DefaultFlagSafetyPolicy
import com.miscompras.backend.flags.FlagSafetyPolicy
import com.miscompras.core.contracts.flags.FlagAccessError
import com.miscompras.core.contracts.flags.FlagAccessException
import com.miscompras.core.contracts.flags.FlagErrorCodes
import com.miscompras.core.contracts.flags.FlagValueParser
import com.miscompras.core.models.FlagEntry
import com.miscompras.core.models.FlagEntryError
import com.miscompras.core.models.FlagEvaluationContext
import com.miscompras.core.models.FlagValue
import com.miscompras.core.models.FlagValueType
import io.getunleash.DefaultUnleash
import io.getunleash.Unleash
import io.getunleash.UnleashContext
import io.getunleash.UnleashException
import io.getunleash.event.ClientFeaturesResponse
import io.getunleash.event.UnleashEvent
import io.getunleash.event.UnleashReady
import io.getunleash.event.UnleashSubscriber
import io.getunleash.util.UnleashConfig
import io.getunleash.variant.Variant
import org.slf4j.LoggerFactory
import java.io.IOException
import java.net.SocketTimeoutException
import java.time.Duration
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Testable wrapper port around the official Unleash JVM SDK (`io.getunleash:unleash-client-java`),
 * isolating all `io.getunleash.*` types strictly inside `flags/unleash/`.
 */
interface UnleashSdkClient : AutoCloseable {
    /**
     * Starts background toggle polling idempotently once shutdown hooks and database lifecycle
     * are initialized, avoiding leaked polling threads if startup fails early.
     */
    fun start() {
        // Default no-op for in-memory test doubles.
    }

    /** Returns true once Unleash has successfully fetched or restored toggle state. */
    fun isInitialized(): Boolean

    /** Returns the set of known toggle names currently registered in the SDK repository. */
    fun listToggleNames(): Set<String>

    /**
     * Evaluates a single flat toggle [key] using a Zero-Knowledge sanitized `UnleashContext`.
     *
     * @throws FlagAccessException (`Unauthorized`, `Timeout`, or `ProviderUnavailable`).
     */
    fun evaluateToggle(
        key: String,
        context: FlagEvaluationContext,
        environmentKey: String,
    ): FlagEntry?

    /** Stops background polling threads and releases SDK resources idempotently. */
    fun shutdown()

    override fun close() {
        shutdown()
    }

    companion object {
        const val SOURCE_NAME: String = "unleash"
    }
}

/**
 * Default [UnleashSdkClient] backed by [DefaultUnleash] with deferred non-blocking startup
 * (`start()` + `synchronousFetchOnInitialisation(false)`), strict Zero-Knowledge context
 * sanitization via [FlagSafetyPolicy], HTTP status/failure classification, and idempotent shutdown.
 */
class DefaultUnleashSdkClient(
    private val config: UnleashSdkConfig,
    private val flagValueParser: FlagValueParser,
    private val flagSafetyPolicy: FlagSafetyPolicy,
    unleashInstance: Unleash? = null,
) : UnleashSdkClient {
    private val initialized = AtomicBoolean(unleashInstance != null)
    private val shutdownCalled = AtomicBoolean(false)
    private val lastFailure = AtomicReference<FailureState?>(null)
    private val unleashRef = AtomicReference<Unleash?>(unleashInstance)

    private val subscriber =
        object : UnleashSubscriber {
            override fun onReady(unleashReady: UnleashReady) {
                initialized.set(true)
                lastFailure.set(null)
            }

            override fun togglesFetched(toggleResponse: ClientFeaturesResponse) {
                when (toggleResponse.httpStatusCode) {
                    in 200..299, 304 -> {
                        initialized.set(true)
                        lastFailure.set(null)
                    }

                    401, 403 -> {
                        lastFailure.set(FailureState.UNAUTHORIZED)
                        logger.warn("Unleash server rejected authorization credentials (status={})", toggleResponse.httpStatusCode)
                    }

                    408, 504 -> {
                        lastFailure.set(FailureState.TIMEOUT)
                        logger.warn("Unleash toggle fetch timed out (status={})", toggleResponse.httpStatusCode)
                    }

                    else -> {
                        lastFailure.set(FailureState.UNAVAILABLE)
                        logger.warn("Unleash toggle fetch failed (status={})", toggleResponse.httpStatusCode)
                    }
                }
            }

            override fun onError(unleashException: UnleashException) {
                val state = classifyException(unleashException)
                lastFailure.set(state)
                logger.warn("Unleash SDK error [category={}, type={}]", state, unleashException.javaClass.simpleName)
            }

            override fun on(unleashEvent: UnleashEvent) {
                if (unleashEvent is UnleashReady) {
                    initialized.set(true)
                    lastFailure.set(null)
                }
            }
        }

    @Synchronized
    override fun start() {
        if (shutdownCalled.get() || unleashRef.get() != null) return
        val apiUrl =
            config.apiUrl?.takeIf { it.isNotBlank() }
                ?: throw FlagAccessException(FlagAccessError.ProviderUnavailable())
        val apiToken =
            config.apiToken?.takeIf { it.isNotBlank() }
                ?: throw FlagAccessException(FlagAccessError.Unauthorized())
        val unleashConfig =
            UnleashConfig
                .builder()
                .appName(config.appName)
                .instanceId(config.instanceId)
                .unleashAPI(apiUrl)
                .apiKey(apiToken)
                .fetchTogglesInterval(config.fetchIntervalSeconds)
                .fetchTogglesConnectTimeout(Duration.ofMillis(config.connectTimeoutMs))
                .fetchTogglesReadTimeout(Duration.ofMillis(config.readTimeoutMs))
                .synchronousFetchOnInitialisation(false)
                .subscriber(subscriber)
                .build()
        unleashRef.set(DefaultUnleash(unleashConfig))
    }

    override fun isInitialized(): Boolean = initialized.get()

    override fun listToggleNames(): Set<String> {
        val client = ensureReadyOrThrow()
        return runCatching {
            client
                .more()
                .featureToggleNames
                .map { it.trim().lowercase() }
                .filter { it.isNotEmpty() }
                .toSet()
        }.getOrElse { ex ->
            throw toFlagAccessException(ex)
        }
    }

    override fun evaluateToggle(
        key: String,
        context: FlagEvaluationContext,
        environmentKey: String,
    ): FlagEntry? {
        val client = ensureReadyOrThrow()
        val normalizedKey = key.trim().lowercase()
        if (normalizedKey.isEmpty() || flagSafetyPolicy.isProhibitedKey(normalizedKey)) {
            return null
        }
        val unleashContext = buildSafeUnleashContext(context, environmentKey, flagSafetyPolicy)
        return runCatching {
            val enabled = client.isEnabled(normalizedKey, unleashContext, false)
            val variant = client.getVariant(normalizedKey, unleashContext)
            mapToggleAndVariant(
                enabled = enabled,
                variant = variant,
                parser = flagValueParser,
                safetyPolicy = flagSafetyPolicy,
            )
        }.getOrElse { ex ->
            throw toFlagAccessException(ex)
        }
    }

    @Synchronized
    override fun shutdown() {
        if (shutdownCalled.compareAndSet(false, true)) {
            val existing = unleashRef.getAndSet(null) ?: return
            runCatching {
                existing.shutdown()
            }.onFailure { ex ->
                logger.debug("Error shutting down Unleash SDK: {}", ex.javaClass.simpleName)
            }
        }
    }

    private fun ensureReadyOrThrow(): Unleash {
        if (lastFailure.get() == FailureState.UNAUTHORIZED) {
            throw FlagAccessException(
                FlagAccessError.Unauthorized(
                    safeMessage = "Unleash server rejected server credentials.",
                ),
            )
        }
        val client = unleashRef.get()
        if (client == null || !initialized.get()) {
            when (lastFailure.get()) {
                FailureState.TIMEOUT ->
                    throw FlagAccessException(
                        FlagAccessError.Timeout(retryAfterSeconds = DEFAULT_RETRY_AFTER_SECONDS),
                    )

                else ->
                    throw FlagAccessException(
                        FlagAccessError.ProviderUnavailable(
                            retryAfterSeconds = DEFAULT_RETRY_AFTER_SECONDS,
                            safeMessage = "Unleash SDK is not initialized yet.",
                        ),
                    )
            }
        }
        return client
    }

    private fun classifyException(ex: Throwable): FailureState {
        var current: Throwable? = ex
        while (current != null) {
            when (current) {
                is SocketTimeoutException -> return FailureState.TIMEOUT
                is IOException -> {
                    val msg = current.message?.lowercase().orEmpty()
                    if (msg.contains("timed out") || msg.contains("timeout")) return FailureState.TIMEOUT
                    return FailureState.UNAVAILABLE
                }
            }
            val msg = current.message?.lowercase().orEmpty()
            if (msg.contains("401") || msg.contains("403") || msg.contains("unauthorized") || msg.contains("forbidden")) {
                return FailureState.UNAUTHORIZED
            }
            current = current.cause
        }
        return FailureState.UNAVAILABLE
    }

    private fun toFlagAccessException(ex: Throwable): FlagAccessException =
        when (classifyException(ex)) {
            FailureState.UNAUTHORIZED ->
                FlagAccessException(
                    FlagAccessError.Unauthorized(
                        safeMessage = "Unleash server rejected server credentials.",
                    ),
                    cause = ex,
                )

            FailureState.TIMEOUT ->
                FlagAccessException(
                    FlagAccessError.Timeout(retryAfterSeconds = DEFAULT_RETRY_AFTER_SECONDS),
                    cause = ex,
                )

            FailureState.UNAVAILABLE ->
                FlagAccessException(
                    FlagAccessError.ProviderUnavailable(retryAfterSeconds = DEFAULT_RETRY_AFTER_SECONDS),
                    cause = ex,
                )
        }

    private enum class FailureState {
        UNAUTHORIZED,
        TIMEOUT,
        UNAVAILABLE,
    }

    companion object {
        private const val DEFAULT_RETRY_AFTER_SECONDS: Long = 10L
        private val logger = LoggerFactory.getLogger(DefaultUnleashSdkClient::class.java)

        /**
         * Builds a Zero-Knowledge sanitized [UnleashContext] containing ONLY `userId`,
         * translated `environment`, `platform`, and non-sensitive attributes.
         */
        internal fun buildSafeUnleashContext(
            context: FlagEvaluationContext,
            environmentKey: String,
            safetyPolicy: FlagSafetyPolicy = DefaultFlagSafetyPolicy(),
        ): UnleashContext {
            val builder =
                UnleashContext
                    .builder()
                    .environment(environmentKey)
                    .addProperty("platform", context.platform.name)
            context.userId?.takeIf { it.isNotBlank() }?.let { builder.userId(it) }
            context.attributes.forEach { (rawKey, rawValue) ->
                val normalizedKey = rawKey.trim()
                if (normalizedKey.isNotEmpty() &&
                    !safetyPolicy.isProhibitedKey(normalizedKey) &&
                    !safetyPolicy.isProhibitedValue(rawValue)
                ) {
                    builder.addProperty(normalizedKey, rawValue)
                }
            }
            return builder.build()
        }

        /**
         * Maps an Unleash toggle boolean and optional [Variant] payload to a typed [FlagEntry].
         */
        internal fun mapToggleAndVariant(
            enabled: Boolean,
            variant: Variant?,
            parser: FlagValueParser,
            safetyPolicy: FlagSafetyPolicy = DefaultFlagSafetyPolicy(),
        ): FlagEntry {
            val payload = if (enabled && variant != null && variant.isEnabled) variant.payload.orElse(null) else null
            if (payload != null) {
                val payloadType = payload.type.trim().lowercase()
                val payloadValue = payload.value.orEmpty()
                if (safetyPolicy.isProhibitedValue(payloadValue)) {
                    return FlagEntry.Failed(
                        FlagEntryError(
                            code = FlagErrorCodes.FLAG_INELIGIBLE,
                            reason = "Flag payload was rejected by Zero-Knowledge policy.",
                            details = mapOf("source" to UnleashSdkClient.SOURCE_NAME),
                        ),
                    )
                }
                return when (payloadType) {
                    "string" -> parser.parse(payloadValue, FlagValueType.STRING, UnleashSdkClient.SOURCE_NAME)
                    "json" -> parser.parse(payloadValue, FlagValueType.JSON, UnleashSdkClient.SOURCE_NAME)
                    "number", "long", "int" -> parser.parse(payloadValue, FlagValueType.LONG, UnleashSdkClient.SOURCE_NAME)
                    "boolean" -> parser.parse(payloadValue, FlagValueType.BOOLEAN, UnleashSdkClient.SOURCE_NAME)
                    "" -> FlagEntry.Resolved(FlagValue.BooleanValue(enabled))
                    else ->
                        FlagEntry.Failed(
                            FlagEntryError(
                                code = FlagErrorCodes.FLAG_TYPE_MISMATCH,
                                reason = "Unsupported Unleash variant payload type.",
                                details =
                                    mapOf(
                                        "expected_type" to "boolean|string|long|json",
                                        "actual_type" to payloadType,
                                        "source" to UnleashSdkClient.SOURCE_NAME,
                                    ),
                            ),
                        )
                }
            }
            return FlagEntry.Resolved(FlagValue.BooleanValue(enabled))
        }
    }
}
