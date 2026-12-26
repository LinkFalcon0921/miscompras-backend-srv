package com.miscompras.backend.flags

import com.miscompras.backend.contracts.config.AppConfig
import com.miscompras.backend.contracts.config.BackendFeatureFlag
import com.miscompras.backend.contracts.config.ConfigSource
import com.miscompras.core.contracts.flags.FlagErrorCodes
import com.miscompras.core.contracts.flags.FlagProviderLink
import com.miscompras.core.models.CoreJson
import com.miscompras.core.models.FlagEntry
import com.miscompras.core.models.FlagEntryError
import com.miscompras.core.models.FlagEntrySerializer
import com.miscompras.core.models.FlagEnvironment
import com.miscompras.core.models.FlagEvaluationContext
import com.miscompras.core.models.FlagPlatform
import com.miscompras.core.models.FlagSnapshot
import com.miscompras.core.models.FlagValue
import com.miscompras.core.models.FlagValueType
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import java.security.MessageDigest

/**
 * Pure environment/config-backed [FlagProviderLink] (`sourceName = "env-bootstrap"`) unifying
 * canonical [BackendFeatureFlag] entries and intentional action-prefixed runtime flags
 * (`IS_`, `LIST_`, `BODY_`, `SYSTEM_COUNT_`, `TEXT_`, `MODE_`) without external SDKs.
 *
 * Security & resilience invariants:
 * - Strictly excludes secrets, connection URLs, tokens, and `EncryptedEnvelope` payloads.
 * - Filters backend-internal flags (`exposeInBootstrap = false`) out of [FlagPlatform.MOBILE] snapshots.
 * - Treats mismatched `context.environment` as descriptive metadata rather than failing with
 *   `ProviderUnavailable`.
 * - Records malformed action-prefixed values per-flag as [FlagEntry.Failed] (`FLAG_TYPE_MISMATCH`)
 *   so one broken flag never fails the entire snapshot.
 */
class EnvBootstrapFlagProviderLink(
    private val appConfig: AppConfig,
    private val configSource: ConfigSource,
    private val environmentKeyMapper: EnvEnvironmentKeyMapper,
) : FlagProviderLink {
    override val sourceName: String = SOURCE_NAME

    private val activeEnvironment: FlagEnvironment =
        environmentKeyMapper.toFlagEnvironment(appConfig.environment)

    private val backendEntries: Map<String, FlagEntry>
    private val mobileEntries: Map<String, FlagEntry>
    private val backendRevision: String
    private val mobileRevision: String

    init {
        val loadedBackend = linkedMapOf<String, FlagEntry>()
        val loadedMobile = linkedMapOf<String, FlagEntry>()

        // 1. Canonical BackendFeatureFlag values (unified with AppConfig.featureFlags)
        BackendFeatureFlag.entries.forEach { flag ->
            val enabled = appConfig.featureFlags[flag.wireKey] ?: flag.defaultEnabled
            val entry = FlagEntry.Resolved(FlagValue.BooleanValue(enabled))
            loadedBackend[flag.wireKey] = entry
            if (flag.exposeInBootstrap) {
                loadedMobile[flag.wireKey] = entry
            }
        }

        // 2. Custom boolean flags already loaded into AppConfig.featureFlags (safe keys only)
        val canonicalWireKeys = BackendFeatureFlag.entries.map { it.wireKey }.toSet()
        appConfig.featureFlags
            .filterKeys { it !in canonicalWireKeys && !isProhibitedKey(it) }
            .forEach { (key, enabled) ->
                val entry = FlagEntry.Resolved(FlagValue.BooleanValue(enabled))
                loadedBackend[key] = entry
                loadedMobile[key] = entry
            }

        // 3. Action-based prefixed runtime flags from ConfigSource (strictly non-secret)
        ACTION_PREFIX_SPECS.forEach { spec ->
            configSource
                .getAllWithPrefix(spec.propertyPrefix, spec.envPrefix)
                .forEach { (suffix, rawValue) ->
                    val normalizedKey = "${spec.keyPrefix}$suffix"
                    if (isProhibitedKey(normalizedKey) || isProhibitedValue(rawValue)) {
                        return@forEach
                    }
                    val entry = parseActionFlag(spec.expectedType, rawValue)
                    loadedBackend[normalizedKey] = entry
                    if (spec.exposeToMobile) {
                        loadedMobile[normalizedKey] = entry
                    }
                }
        }

        backendEntries = loadedBackend.toSortedMap()
        mobileEntries = loadedMobile.toSortedMap()
        backendRevision = computeDeterministicRevision(backendEntries)
        mobileRevision = computeDeterministicRevision(mobileEntries)
    }

    override fun evaluate(
        key: String,
        context: FlagEvaluationContext,
    ): FlagValue? {
        val normalizedKey = key.trim().lowercase()
        val entry = entriesFor(context.platform)[normalizedKey] ?: return null
        return (entry as? FlagEntry.Resolved)?.data
    }

    override fun evaluateSnapshot(context: FlagEvaluationContext): FlagSnapshot {
        val entries = entriesFor(context.platform)
        val revision = if (context.platform == FlagPlatform.BACKEND) backendRevision else mobileRevision
        return FlagSnapshot(
            environment = activeEnvironment,
            platform = context.platform,
            revision = revision,
            flags = entries,
            source = sourceName,
        )
    }

    private fun entriesFor(platform: FlagPlatform): Map<String, FlagEntry> =
        when (platform) {
            FlagPlatform.MOBILE -> mobileEntries
            FlagPlatform.BACKEND -> backendEntries
        }

    private fun parseActionFlag(
        expectedType: FlagValueType,
        rawValue: String,
    ): FlagEntry =
        when (expectedType) {
            FlagValueType.BOOLEAN -> parseBooleanEntry(rawValue)
            FlagValueType.LONG -> parseLongEntry(rawValue)
            FlagValueType.STRING -> FlagEntry.Resolved(FlagValue.StringValue(rawValue))
            FlagValueType.JSON -> parseJsonEntry(rawValue)
        }

    private fun parseBooleanEntry(rawValue: String): FlagEntry =
        when (rawValue.trim().lowercase()) {
            "true", "1", "yes", "on" -> FlagEntry.Resolved(FlagValue.BooleanValue(true))
            "false", "0", "no", "off" -> FlagEntry.Resolved(FlagValue.BooleanValue(false))
            else ->
                mismatchEntry(
                    expectedType = FlagValueType.BOOLEAN,
                    actualType = FlagValueType.STRING,
                )
        }

    private fun parseLongEntry(rawValue: String): FlagEntry {
        val parsed = rawValue.trim().toLongOrNull()
        return if (parsed != null) {
            FlagEntry.Resolved(FlagValue.LongValue(parsed))
        } else {
            mismatchEntry(
                expectedType = FlagValueType.LONG,
                actualType = FlagValueType.STRING,
            )
        }
    }

    private fun parseJsonEntry(rawValue: String): FlagEntry {
        val trimmed = rawValue.trim()
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            return runCatching {
                FlagEntry.Resolved(FlagValue.JsonValue(CoreJson.parseToJsonElement(trimmed)))
            }.getOrElse {
                mismatchEntry(
                    expectedType = FlagValueType.JSON,
                    actualType = FlagValueType.STRING,
                )
            }
        }
        // Convenience CSV list support for LIST_* values (e.g., "co,mx,ar")
        val items =
            trimmed
                .split(',')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .map { JsonPrimitive(it) }
        return if (items.isNotEmpty()) {
            FlagEntry.Resolved(FlagValue.JsonValue(JsonArray(items)))
        } else {
            mismatchEntry(
                expectedType = FlagValueType.JSON,
                actualType = FlagValueType.STRING,
            )
        }
    }

    private fun mismatchEntry(
        expectedType: FlagValueType,
        actualType: FlagValueType,
    ): FlagEntry.Failed =
        FlagEntry.Failed(
            FlagEntryError(
                code = FlagErrorCodes.FLAG_TYPE_MISMATCH,
                reason = "Configured flag value could not be parsed as expected type.",
                details =
                    mapOf(
                        "expected_type" to expectedType.wireName,
                        "actual_type" to actualType.wireName,
                        "source" to sourceName,
                    ),
            ),
        )

    private data class ActionPrefixSpec(
        val propertyPrefix: String,
        val envPrefix: String,
        val keyPrefix: String,
        val expectedType: FlagValueType,
        val exposeToMobile: Boolean,
    )

    companion object {
        const val SOURCE_NAME: String = "env-bootstrap"

        private val ACTION_PREFIX_SPECS: List<ActionPrefixSpec> =
            listOf(
                ActionPrefixSpec(
                    propertyPrefix = "flags.is.",
                    envPrefix = "IS_",
                    keyPrefix = "is_",
                    expectedType = FlagValueType.BOOLEAN,
                    exposeToMobile = true,
                ),
                ActionPrefixSpec(
                    propertyPrefix = "flags.list.",
                    envPrefix = "LIST_",
                    keyPrefix = "list_",
                    expectedType = FlagValueType.JSON,
                    exposeToMobile = true,
                ),
                ActionPrefixSpec(
                    propertyPrefix = "flags.body.",
                    envPrefix = "BODY_",
                    keyPrefix = "body_",
                    expectedType = FlagValueType.JSON,
                    exposeToMobile = true,
                ),
                ActionPrefixSpec(
                    propertyPrefix = "flags.system_count.",
                    envPrefix = "SYSTEM_COUNT_",
                    keyPrefix = "system_count_",
                    expectedType = FlagValueType.LONG,
                    exposeToMobile = true,
                ),
                ActionPrefixSpec(
                    propertyPrefix = "flags.text.",
                    envPrefix = "TEXT_",
                    keyPrefix = "text_",
                    expectedType = FlagValueType.STRING,
                    exposeToMobile = true,
                ),
                ActionPrefixSpec(
                    propertyPrefix = "flags.mode.",
                    envPrefix = "MODE_",
                    keyPrefix = "mode_",
                    expectedType = FlagValueType.STRING,
                    exposeToMobile = true,
                ),
            )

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
            )

        private val PROHIBITED_KEY_TOKENS: Set<String> =
            setOf(
                "token",
                "secret",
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

        internal fun isProhibitedKey(rawKey: String): Boolean {
            val normalized = rawKey.trim().lowercase()
            if (normalized.isEmpty()) return true
            if (normalized in PROHIBITED_EXACT_KEYS) return true
            val tokens = normalized.split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }
            return tokens.any { it in PROHIBITED_KEY_TOKENS }
        }

        internal fun isProhibitedValue(rawValue: String): Boolean {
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

        internal fun computeDeterministicRevision(entries: Map<String, FlagEntry>): String {
            val digest = MessageDigest.getInstance("SHA-256")
            entries.toSortedMap().forEach { (key, entry) ->
                digest.update(key.toByteArray(Charsets.UTF_8))
                digest.update('='.code.toByte())
                digest.update(CoreJson.encodeToString(FlagEntrySerializer, entry).toByteArray(Charsets.UTF_8))
                digest.update('\n'.code.toByte())
            }
            val hex = digest.digest().joinToString(separator = "") { "%02x".format(it) }
            return "env-${hex.take(16)}"
        }
    }
}
