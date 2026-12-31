package com.miscompras.backend.contracts.common

/**
 * Strategy port for redacting a single `(key, value)` pair before it is written to logs or `toString()`.
 */
interface SafeValueRedactionStrategy {
    /** Returns a redacted representation if this strategy applies, or `null` to pass to the next link. */
    fun redact(
        key: String,
        value: Any?,
    ): String?
}

/**
 * Chain of Responsibility link wrapping [SafeValueRedactionStrategy] for composable log redaction.
 */
abstract class SafeRedactionChainLink : SafeValueRedactionStrategy {
    private var next: SafeRedactionChainLink? = null

    fun linkWith(nextLink: SafeRedactionChainLink): SafeRedactionChainLink {
        this.next = nextLink
        return nextLink
    }

    override fun redact(
        key: String,
        value: Any?,
    ): String? = tryRedact(key, value) ?: next?.redact(key, value)

    protected abstract fun tryRedact(
        key: String,
        value: Any?,
    ): String?

    companion object {
        fun link(vararg links: SafeRedactionChainLink): SafeRedactionChainLink {
            require(links.isNotEmpty()) { "At least one SafeRedactionChainLink is required." }
            for (i in 0 until links.lastIndex) {
                links[i].linkWith(links[i + 1])
            }
            return links.first()
        }
    }
}

/**
 * Redacts values whose key name indicates a secret, password, token, API key, or credential.
 */
class SecretKeyRedactionLink : SafeRedactionChainLink() {
    override fun tryRedact(
        key: String,
        value: Any?,
    ): String? {
        val normalized = key.trim().lowercase()
        val isSensitive = SENSITIVE_KEY_MARKERS.any { marker -> normalized.contains(marker) }
        if (!isSensitive) return null
        return when (value) {
            null -> "null"
            is Collection<*> -> if (value.isEmpty()) "[]" else "[*** (${value.size})]"
            is Map<*, *> -> if (value.isEmpty()) "{}" else "{*** (${value.size})}"
            else -> if (value.toString().isBlank()) "<empty>" else "***"
        }
    }

    private companion object {
        val SENSITIVE_KEY_MARKERS =
            setOf(
                "password",
                "secret",
                "token",
                "apikey",
                "api_key",
                "credential",
                "private",
                "auth",
                "email",
                "deviceinstallation",
                "device_installation",
                "devicehash",
                "device_hash",
                "pepper",
                "codeverifier",
                "code_verifier",
                "handoff",
                "nonce",
                "clientsecret",
                "client_secret",
            )
    }
}

/**
 * Redacts embedded `user:password@` credentials inside JDBC, Redis, or HTTP(S) URLs.
 */
class UrlCredentialsRedactionLink : SafeRedactionChainLink() {
    override fun tryRedact(
        key: String,
        value: Any?,
    ): String? {
        val raw = value as? String ?: return null
        if (!raw.contains("://") || !raw.contains("@")) return null
        return URL_CREDENTIALS_REGEX.replace(raw) { match ->
            "${match.groupValues[1]}***:***@"
        }
    }

    private companion object {
        val URL_CREDENTIALS_REGEX = Regex("([a-zA-Z0-9+.-]+://)([^/@\\s]+)@")
    }
}

/**
 * Redacts `Bearer <token>` headers and compact JWTs (`eyJ...`) regardless of key name.
 */
class BearerAndJwtRedactionLink : SafeRedactionChainLink() {
    override fun tryRedact(
        key: String,
        value: Any?,
    ): String? {
        val raw = value as? String ?: return null
        val trimmed = raw.trim()
        if (trimmed.startsWith("Bearer ", ignoreCase = true)) {
            return "Bearer ***"
        }
        if (trimmed.startsWith("eyJ") && trimmed.split('.').let { it.size == 3 && it.all(String::isNotBlank) }) {
            return "***"
        }
        return null
    }
}

/**
 * Safe `toString()` / log formatter applying a CoR + Strategy redaction pipeline.
 */
object SafeObjectLogFormatter {
    private val defaultChain: SafeRedactionChainLink =
        SafeRedactionChainLink.link(
            SecretKeyRedactionLink(),
            UrlCredentialsRedactionLink(),
            BearerAndJwtRedactionLink(),
        )

    fun format(
        typeName: String,
        vararg fields: Pair<String, Any?>,
        chain: SafeRedactionChainLink = defaultChain,
    ): String =
        fields.joinToString(
            separator = ", ",
            prefix = "$typeName(",
            postfix = ")",
        ) { (key, value) ->
            val safeValue = chain.redact(key, value) ?: value.toString()
            "$key=$safeValue"
        }
}
