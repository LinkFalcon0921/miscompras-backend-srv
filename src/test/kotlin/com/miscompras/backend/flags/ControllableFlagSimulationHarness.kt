package com.miscompras.backend.flags

import com.miscompras.backend.contracts.cache.CacheStore
import com.miscompras.backend.contracts.common.ClockProvider
import com.miscompras.backend.contracts.health.ComponentHealth
import com.miscompras.backend.contracts.health.HealthStatus
import com.miscompras.backend.flags.unleash.UnleashSdkClient
import com.miscompras.core.contracts.flags.FlagAccessError
import com.miscompras.core.contracts.flags.FlagAccessException
import com.miscompras.core.contracts.flags.FlagErrorCodes
import com.miscompras.core.models.FlagEntry
import com.miscompras.core.models.FlagEntryError
import com.miscompras.core.models.FlagEvaluationContext
import com.miscompras.core.models.FlagValue
import kotlinx.serialization.json.JsonElement
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration

/**
 * Reusable in-memory simulation harness for testing live feature flag toggles, per-flag
 * `FLAG_TYPE_MISMATCH` failures, transient/security Unleash failures, and deterministic L1/L2
 * cache TTL expiration or outages within a single `testApplication` instance.
 */
class ControllableFlagSimulationHarness {
    val unleashClient: MutableUnleashSdkClient = MutableUnleashSdkClient()
    val cacheStore: ControllableCacheStore = ControllableCacheStore()
    val clock: MutableSimulationClock = MutableSimulationClock()

    fun reset() {
        unleashClient.reset()
        cacheStore.reset()
        clock.reset()
    }
}

/**
 * Deterministic [ClockProvider] allowing instant L1/L2 TTL advancement without `Thread.sleep`.
 */
class MutableSimulationClock(
    private val initialEpochMs: Long = 1_750_000_000_000L,
) : ClockProvider {
    private val epochMs = AtomicLong(initialEpochMs)

    override fun nowEpochMillis(): Long = epochMs.get()

    override fun nowIsoUtc(): String = Instant.ofEpochMilli(epochMs.get()).toString()

    fun advanceSeconds(seconds: Long) {
        epochMs.addAndGet(seconds * 1_000L)
    }

    fun reset() {
        epochMs.set(initialEpochMs)
    }
}

/**
 * Controllable [UnleashSdkClient] double allowing hot mutations and failure injection.
 */
class MutableUnleashSdkClient : UnleashSdkClient {
    private val entries = ConcurrentHashMap<String, FlagEntry>()
    private val initialized = AtomicBoolean(true)
    private val injectedFailure = AtomicReference<FlagAccessException?>(null)
    val shutdownCount = AtomicInteger(0)

    fun setBoolean(
        key: String,
        value: Boolean,
    ) {
        entries[key.trim().lowercase()] = FlagEntry.Resolved(FlagValue.BooleanValue(value))
    }

    fun setString(
        key: String,
        value: String,
    ) {
        entries[key.trim().lowercase()] = FlagEntry.Resolved(FlagValue.StringValue(value))
    }

    fun setLong(
        key: String,
        value: Long,
    ) {
        entries[key.trim().lowercase()] = FlagEntry.Resolved(FlagValue.LongValue(value))
    }

    fun setJson(
        key: String,
        value: JsonElement,
    ) {
        entries[key.trim().lowercase()] = FlagEntry.Resolved(FlagValue.JsonValue(value))
    }

    fun setTypeMismatch(
        key: String,
        expectedType: String,
        actualType: String = "string",
    ) {
        entries[key.trim().lowercase()] =
            FlagEntry.Failed(
                FlagEntryError(
                    code = FlagErrorCodes.FLAG_TYPE_MISMATCH,
                    reason = "Simulated flag type mismatch.",
                    details =
                        mapOf(
                            "expected_type" to expectedType,
                            "actual_type" to actualType,
                            "source" to "unleash",
                        ),
                ),
            )
    }

    fun remove(key: String) {
        entries.remove(key.trim().lowercase())
    }

    fun injectFailure(error: FlagAccessError) {
        injectedFailure.set(FlagAccessException(error))
    }

    fun clearFailure() {
        injectedFailure.set(null)
    }

    fun setInitialized(ready: Boolean) {
        initialized.set(ready)
    }

    fun reset() {
        entries.clear()
        injectedFailure.set(null)
        initialized.set(true)
        shutdownCount.set(0)
    }

    override fun isInitialized(): Boolean = initialized.get()

    override fun listToggleNames(): Set<String> {
        injectedFailure.get()?.let { throw it }
        if (!initialized.get()) {
            throw FlagAccessException(FlagAccessError.ProviderUnavailable(safeMessage = "Simulated uninitialized SDK."))
        }
        return entries.keys.toSet()
    }

    override fun evaluateToggle(
        key: String,
        context: FlagEvaluationContext,
        environmentKey: String,
    ): FlagEntry? {
        injectedFailure.get()?.let { throw it }
        if (!initialized.get()) {
            throw FlagAccessException(FlagAccessError.ProviderUnavailable(safeMessage = "Simulated uninitialized SDK."))
        }
        return entries[key.trim().lowercase()]
    }

    override fun shutdown() {
        shutdownCount.incrementAndGet()
    }
}

/**
 * Controllable [CacheStore] supporting instant expiration ([clear]) and simulated read/write failures.
 */
class ControllableCacheStore : CacheStore {
    override val componentName: String = "controllable-cache"
    private val data = ConcurrentHashMap<String, String>()
    private val failReads = AtomicBoolean(false)
    private val failWrites = AtomicBoolean(false)

    fun expireAll() {
        data.clear()
    }

    fun setFailReads(fail: Boolean) {
        failReads.set(fail)
    }

    fun setFailWrites(fail: Boolean) {
        failWrites.set(fail)
    }

    fun reset() {
        data.clear()
        failReads.set(false)
        failWrites.set(false)
    }

    override suspend fun get(key: String): String? {
        if (failReads.get()) throw IllegalStateException("Simulated cache read outage")
        return data[key]
    }

    override suspend fun set(
        key: String,
        value: String,
        ttl: Duration,
    ) {
        if (failWrites.get()) throw IllegalStateException("Simulated cache write outage")
        data[key] = value
    }

    override suspend fun delete(key: String): Boolean = data.remove(key) != null

    override suspend fun ping(): Boolean = !failReads.get()

    override suspend fun checkHealth(): ComponentHealth =
        if (failReads.get()) {
            ComponentHealth(componentName, HealthStatus.Unhealthy("Simulated cache outage"))
        } else {
            ComponentHealth(componentName, HealthStatus.Healthy)
        }

    override fun close() {
        data.clear()
    }
}
