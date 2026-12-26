package com.miscompras.backend.config

import com.miscompras.backend.contracts.config.ConfigSource
import java.net.URI

/**
 * Shared fail-fast parsing and error-accumulation context used by config section loaders.
 *
 * Strict boolean contract: accepts only `true`, `false`, `on`, and `off` (case-insensitive).
 * Undefined or blank values fall back to [default]; any other text records a validation error.
 */
internal class ConfigParsingContext(
    val source: ConfigSource,
    val errors: MutableList<String> = mutableListOf(),
) {
    fun get(
        propertyKey: String,
        envKey: String,
    ): String? = source.get(propertyKey, envKey)

    fun requireNonBlank(
        propertyKey: String,
        envKey: String,
    ): String {
        val value = source.get(propertyKey, envKey)
        if (value.isNullOrBlank()) {
            errors += "Missing required configuration: $propertyKey (or env $envKey)"
            return ""
        }
        return value.trim()
    }

    fun parseInt(
        propertyKey: String,
        envKey: String,
        default: Int,
        min: Int = 1,
        max: Int = Int.MAX_VALUE,
    ): Int {
        val raw = source.get(propertyKey, envKey)?.trim()?.takeIf { it.isNotEmpty() } ?: return default
        val parsed = raw.toIntOrNull()
        if (parsed == null || parsed !in min..max) {
            errors += "Invalid $propertyKey/$envKey='$raw'. Expected integer in $min..$max."
            return default
        }
        return parsed
    }

    fun parseLong(
        propertyKey: String,
        envKey: String,
        default: Long,
        min: Long = 1L,
    ): Long {
        val raw = source.get(propertyKey, envKey)?.trim()?.takeIf { it.isNotEmpty() } ?: return default
        val parsed = raw.toLongOrNull()
        if (parsed == null || parsed < min) {
            errors += "Invalid $propertyKey/$envKey='$raw'. Expected long >= $min."
            return default
        }
        return parsed
    }

    fun parseStrictBoolean(
        propertyKey: String,
        envKey: String,
        default: Boolean,
    ): Boolean {
        val raw = source.get(propertyKey, envKey)?.trim()?.takeIf { it.isNotEmpty() } ?: return default
        return when (raw.lowercase()) {
            "true", "on" -> true
            "false", "off" -> false
            else -> {
                errors += "Invalid boolean $propertyKey/$envKey='$raw'. Expected true, false, on, or off."
                default
            }
        }
    }

    fun validateHttpUrl(
        rawUrl: String,
        label: String,
    ) {
        val parsed = runCatching { URI(rawUrl) }.getOrNull()
        val scheme = parsed?.scheme?.lowercase()
        if (parsed == null || (scheme != "http" && scheme != "https") || parsed.host.isNullOrBlank()) {
            errors += "Invalid $label='$rawUrl'. Must be a valid http:// or https:// URL."
        }
    }
}
