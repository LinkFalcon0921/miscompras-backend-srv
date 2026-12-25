package com.miscompras.backend.contracts.config

/**
 * Abstract lookup port for hierarchical runtime configuration resolution.
 *
 * Standard precedence enforced by the backend implementation:
 * 1. `.properties` file (e.g. `application.properties` or path configured in `APP_CONFIG_FILE`)
 * 2. `.env` / OS environment variables (`System::getenv`)
 * 3. Safe fallback defaults declared in contract configuration objects (never rigid prod overrides)
 */
interface ConfigSource {
    /**
     * Resolves a configuration value by checking [propertyKey] first (priority 1)
     * and falling back to [envKey] (priority 2). Returns `null` if neither is present or non-blank.
     */
    fun get(
        propertyKey: String,
        envKey: String,
    ): String?

    /** Returns all resolved key/value pairs matching [propertyPrefix] or [envPrefix] for dynamic maps (e.g. custom feature flags). */
    fun getAllWithPrefix(
        propertyPrefix: String,
        envPrefix: String,
    ): Map<String, String> = emptyMap()
}
