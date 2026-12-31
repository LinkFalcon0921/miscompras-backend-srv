package com.miscompras.backend.infrastructure.auth.rauthy

import com.miscompras.backend.contracts.auth.OidcHandoffPayload
import com.miscompras.backend.contracts.auth.OidcPendingState
import com.miscompras.backend.contracts.auth.OidcStateStore
import com.miscompras.backend.contracts.cache.CacheEntryOptions
import com.miscompras.backend.contracts.cache.CacheKeyBuilder
import com.miscompras.backend.contracts.cache.CacheStore
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.security.MessageDigest
import kotlin.time.Duration.Companion.seconds

/**
 * Valkey/InMemory-backed [OidcStateStore] hashing raw `state` and `handoff_code` values with
 * SHA-256 and consuming them atomically via [CacheStore.getAndDelete] (`GETDEL`).
 */
class DefaultValkeyOidcStateStore(
    private val cacheStore: CacheStore,
    private val cacheKeyBuilder: CacheKeyBuilder,
    private val json: Json = Json { ignoreUnknownKeys = true },
) : OidcStateStore {
    override suspend fun saveState(
        rawState: String,
        pending: OidcPendingState,
        ttlSeconds: Long,
    ) {
        val key = stateKey(rawState)
        val encoded = json.encodeToString(pending)
        cacheStore.set(
            key = key,
            value = encoded,
            options = CacheEntryOptions(ttl = ttlSeconds.seconds, overwriteExisting = false),
        )
    }

    override suspend fun consumeState(rawState: String): OidcPendingState? {
        if (rawState.isBlank()) return null
        val raw = cacheStore.getAndDelete(stateKey(rawState)) ?: return null
        return runCatching { json.decodeFromString<OidcPendingState>(raw) }.getOrNull()
    }

    override suspend fun saveHandoff(
        rawHandoffCode: String,
        payload: OidcHandoffPayload,
        ttlSeconds: Long,
    ) {
        val key = handoffKey(rawHandoffCode)
        val encoded = json.encodeToString(payload)
        cacheStore.set(
            key = key,
            value = encoded,
            options = CacheEntryOptions(ttl = ttlSeconds.seconds, overwriteExisting = false),
        )
    }

    override suspend fun consumeHandoff(rawHandoffCode: String): OidcHandoffPayload? {
        if (rawHandoffCode.isBlank()) return null
        val raw = cacheStore.getAndDelete(handoffKey(rawHandoffCode)) ?: return null
        return runCatching { json.decodeFromString<OidcHandoffPayload>(raw) }.getOrNull()
    }

    private fun stateKey(rawState: String): String = cacheKeyBuilder.cacheKey(namespace = STATE_NAMESPACE, id = sha256Hex(rawState))

    private fun handoffKey(rawHandoffCode: String): String =
        cacheKeyBuilder.cacheKey(namespace = HANDOFF_NAMESPACE, id = sha256Hex(rawHandoffCode))

    private fun sha256Hex(input: String): String =
        MessageDigest
            .getInstance("SHA-256")
            .digest(input.toByteArray(Charsets.UTF_8))
            .joinToString(separator = "") { "%02x".format(it) }

    private companion object {
        const val STATE_NAMESPACE: String = "oidc-state"
        const val HANDOFF_NAMESPACE: String = "oidc-handoff"
    }
}
