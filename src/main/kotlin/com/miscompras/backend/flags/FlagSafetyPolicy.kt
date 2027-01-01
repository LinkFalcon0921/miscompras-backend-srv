package com.miscompras.backend.flags

import com.miscompras.backend.contracts.config.BackendFeatureFlag
import com.miscompras.core.models.FlagEvaluationContext

/**
 * Pure Zero-Knowledge safety policy governing which feature flag keys may be exposed to
 * client bootstrap (`FlagPlatform.MOBILE`) and which keys/values are strictly forbidden
 * across all flag providers and evaluation contexts.
 */
interface FlagSafetyPolicy {
    val publicBootstrapAllowlist: Set<String>

    fun buildPublicAllowlist(extraPublicKeys: Set<String> = emptySet()): Set<String>

    fun isProhibitedKey(rawKey: String): Boolean

    fun isProhibitedValue(rawValue: String): Boolean

    fun buildSafeContextKey(context: FlagEvaluationContext): String
}

/**
 * Default [FlagSafetyPolicy] blocking secrets, tokens, connection strings, E2EE payloads,
 * and Unleash credentials from ever entering flag snapshots or external evaluation contexts.
 */
class DefaultFlagSafetyPolicy : FlagSafetyPolicy {
    override val publicBootstrapAllowlist: Set<String> = PUBLIC_BOOTSTRAP_ALLOWLIST

    override fun buildPublicAllowlist(extraPublicKeys: Set<String>): Set<String> =
        publicBootstrapAllowlist +
            extraPublicKeys
                .map { it.trim().lowercase() }
                .filter { it.isNotEmpty() && !isProhibitedKey(it) }

    override fun isProhibitedKey(rawKey: String): Boolean {
        val normalized = rawKey.trim().lowercase()
        if (normalized.isEmpty()) return true
        if (normalized in CANONICAL_WIRE_KEYS) return false
        if (normalized in PROHIBITED_EXACT_KEYS) return true
        val tokens = normalized.split(KEY_SEPARATOR_REGEX).filter { it.isNotEmpty() }
        return tokens.any { it in PROHIBITED_KEY_TOKENS }
    }

    override fun isProhibitedValue(rawValue: String): Boolean {
        val trimmed = rawValue.trim()
        val lower = trimmed.lowercase()
        if (lower.startsWith("bearer ")) return true
        if (trimmed.startsWith("eyJ") && trimmed.split('.').let { it.size == 3 && it.all(String::isNotBlank) }) {
            return true
        }
        if (lower.contains("\"ciphertext\"") && lower.contains("\"nonce\"")) return true
        if (lower.startsWith("jdbc:") ||
            lower.startsWith("postgres://") ||
            lower.startsWith("postgresql://") ||
            lower.startsWith("redis://") ||
            lower.startsWith("rediss://") ||
            lower.startsWith("libsql://")
        ) {
            return true
        }
        return false
    }

    override fun buildSafeContextKey(context: FlagEvaluationContext): String =
        "${context.platform.name.lowercase()}:${context.environment.name.lowercase()}"

    companion object {
        val PUBLIC_BOOTSTRAP_ALLOWLIST: Set<String> =
            BackendFeatureFlag.entries
                .filter { it.exposeInBootstrap }
                .map { it.wireKey }
                .toSet()

        private val CANONICAL_WIRE_KEYS: Set<String> =
            BackendFeatureFlag.entries
                .flatMap { listOf(it.wireKey, it.propertyKey.lowercase()) }
                .toSet()

        private val KEY_SEPARATOR_REGEX: Regex = Regex("[^a-z0-9]+")

        private val PROHIBITED_EXACT_KEYS: Set<String> =
            setOf(
                "database_url",
                "flyway_database_url",
                "database_password",
                "turso_auth_token",
                "jwt_secret",
                "jwt_jwks_url",
                "redis_uri",
                "redis_url",
                "gpr_key",
                "gpr_user",
                "bootstrap_backend_secret",
                "bootstrap_backend_secrets",
                "unleash_api_token",
                "unleash_api_url",
                "unleash_api_key",
                "flags_remote_api_token",
            )

        private val PROHIBITED_KEY_TOKENS: Set<String> =
            setOf(
                "token",
                "secret",
                "secrets",
                "password",
                "passwd",
                "pwd",
                "credential",
                "credentials",
                "authorization",
                "auth",
                "cookie",
                "jwt",
                "jwks",
                "bearer",
                "apikey",
                "ciphertext",
                "nonce",
                "aad",
                "dsn",
                "passphrase",
                "privatekey",
                "roomkey",
                "database",
                "flyway",
                "redis",
                "postgres",
                "turso",
            )
    }
}
