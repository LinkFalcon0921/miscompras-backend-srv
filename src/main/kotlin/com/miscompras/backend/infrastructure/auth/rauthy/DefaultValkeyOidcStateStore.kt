package com.miscompras.backend.infrastructure.auth.rauthy

import com.miscompras.backend.contracts.auth.OidcHandoffPayload
import com.miscompras.backend.contracts.auth.OidcPendingState
import com.miscompras.backend.contracts.auth.OidcStateStore
import com.miscompras.backend.contracts.cache.CacheEntryOptions
import com.miscompras.backend.contracts.cache.CacheKeyBuilder
import com.miscompras.backend.contracts.cache.CacheStore
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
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
        val digest = sha256Hex(rawState)
        val key = cacheKeyBuilder.cacheKey(namespace = STATE_NAMESPACE, id = digest)
        val encoded = json.encodeToString(pending)
        cacheStore.set(
            key = key,
            value = encoded,
            options = CacheEntryOptions(ttl = ttlSeconds.seconds, overwriteExisting = false),
        )
        logger.info(
            "OIDC state stored [namespace={}, keyFingerprint={}, ttlSeconds={}]",
            STATE_NAMESPACE,
            digest.take(FINGERPRINT_LENGTH),
            ttlSeconds,
        )
    }

    override suspend fun consumeState(rawState: String): OidcPendingState? {
        if (rawState.isBlank()) {
            logger.warn("OIDC state consume skipped: blank input [namespace={}]", STATE_NAMESPACE)
            return null
        }
        val digest = sha256Hex(rawState)
        val fingerprint = digest.take(FINGERPRINT_LENGTH)
        val key = cacheKeyBuilder.cacheKey(namespace = STATE_NAMESPACE, id = digest)
        val raw = cacheStore.getAndDelete(key)
        if (raw == null) {
            logger.warn("OIDC state consume miss [namespace={}, keyFingerprint={}]", STATE_NAMESPACE, fingerprint)
            return null
        }
        return runCatching { json.decodeFromString<OidcPendingState>(raw) }
            .onSuccess {
                logger.info("OIDC state consumed [namespace={}, keyFingerprint={}]", STATE_NAMESPACE, fingerprint)
            }.onFailure { ex ->
                logger.warn(
                    "OIDC state consume failed: deserialization error [namespace={}, keyFingerprint={}, errorType={}]",
                    STATE_NAMESPACE,
                    fingerprint,
                    ex.javaClass.simpleName,
                )
            }.getOrNull()
    }

    override suspend fun saveHandoff(
        rawHandoffCode: String,
        payload: OidcHandoffPayload,
        ttlSeconds: Long,
    ) {
        val digest = sha256Hex(rawHandoffCode)
        val key = cacheKeyBuilder.cacheKey(namespace = HANDOFF_NAMESPACE, id = digest)
        val encoded = json.encodeToString(payload)
        cacheStore.set(
            key = key,
            value = encoded,
            options = CacheEntryOptions(ttl = ttlSeconds.seconds, overwriteExisting = false),
        )
        logger.info(
            "OIDC handoff stored [namespace={}, keyFingerprint={}, ttlSeconds={}]",
            HANDOFF_NAMESPACE,
            digest.take(FINGERPRINT_LENGTH),
            ttlSeconds,
        )
    }

    override suspend fun consumeHandoff(rawHandoffCode: String): OidcHandoffPayload? {
        if (rawHandoffCode.isBlank()) {
            logger.warn("OIDC handoff consume skipped: blank input [namespace={}]", HANDOFF_NAMESPACE)
            return null
        }
        val digest = sha256Hex(rawHandoffCode)
        val fingerprint = digest.take(FINGERPRINT_LENGTH)
        val key = cacheKeyBuilder.cacheKey(namespace = HANDOFF_NAMESPACE, id = digest)
        val raw = cacheStore.getAndDelete(key)
        if (raw == null) {
            logger.warn("OIDC handoff consume miss [namespace={}, keyFingerprint={}]", HANDOFF_NAMESPACE, fingerprint)
            return null
        }
        return runCatching { json.decodeFromString<OidcHandoffPayload>(raw) }
            .onSuccess {
                logger.info("OIDC handoff consumed [namespace={}, keyFingerprint={}]", HANDOFF_NAMESPACE, fingerprint)
            }.onFailure { ex ->
                logger.warn(
                    "OIDC handoff consume failed: deserialization error [namespace={}, keyFingerprint={}, errorType={}]",
                    HANDOFF_NAMESPACE,
                    fingerprint,
                    ex.javaClass.simpleName,
                )
            }.getOrNull()
    }

    private fun sha256Hex(input: String): String =
        MessageDigest
            .getInstance("SHA-256")
            .digest(input.toByteArray(Charsets.UTF_8))
            .joinToString(separator = "") { "%02x".format(it) }

    private companion object {
        const val STATE_NAMESPACE: String = "oidc-state"
        const val HANDOFF_NAMESPACE: String = "oidc-handoff"
        const val FINGERPRINT_LENGTH: Int = 8
        val logger = LoggerFactory.getLogger(DefaultValkeyOidcStateStore::class.java)
    }
}
