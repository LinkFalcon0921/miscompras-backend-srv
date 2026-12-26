package com.miscompras.backend.config

import com.miscompras.backend.contracts.config.ConfigSource
import java.io.File
import java.util.Properties

/**
 * Default hierarchical [ConfigSource] enforcing strict configuration precedence:
 * 1. `.properties` file (explicit [propertiesOverride], path in `APP_CONFIG_FILE`, or `./application.properties`).
 * 2. Environment variables / `.env` via [envProvider] (`System::getenv` by default).
 * 3. `null` (signaling callers to apply safe contract defaults).
 *
 * Never logs or exposes secret values.
 */
class DefaultHierarchicalConfigSource(
    private val propertiesMap: Map<String, String> = loadPropertiesFile(),
    private val envProvider: (String) -> String? = System::getenv,
    private val allEnvProvider: () -> Map<String, String> = System::getenv,
) : ConfigSource {
    override fun get(
        propertyKey: String,
        envKey: String,
    ): String? {
        val fromProps = propertiesMap[propertyKey]?.trim()?.takeIf { it.isNotEmpty() }
        if (fromProps != null) return fromProps
        return envProvider(envKey)?.trim()?.takeIf { it.isNotEmpty() }
    }

    override fun getAllWithPrefix(
        propertyPrefix: String,
        envPrefix: String,
    ): Map<String, String> {
        val merged = linkedMapOf<String, String>()

        // Priority 2: environment variables
        allEnvProvider()
            .filterKeys { it.startsWith(envPrefix, ignoreCase = true) }
            .forEach { (key, value) ->
                val trimmed = value.trim()
                if (trimmed.isNotEmpty()) {
                    val normalizedKey = key.substring(envPrefix.length).lowercase()
                    merged[normalizedKey] = trimmed
                }
            }

        // Priority 1: .properties overrides env
        propertiesMap
            .filterKeys { it.startsWith(propertyPrefix) }
            .forEach { (key, value) ->
                val trimmed = value.trim()
                if (trimmed.isNotEmpty()) {
                    val normalizedKey = key.removePrefix(propertyPrefix).replace('.', '_').lowercase()
                    merged[normalizedKey] = trimmed
                }
            }

        return merged
    }

    companion object {
        const val CONFIG_FILE_ENV: String = "APP_CONFIG_FILE"
        const val DEFAULT_PROPERTIES_FILE: String = "application.properties"

        fun loadPropertiesFile(
            explicitPath: String? = System.getenv(CONFIG_FILE_ENV)?.trim()?.takeIf { it.isNotEmpty() },
        ): Map<String, String> {
            val file = File(explicitPath ?: DEFAULT_PROPERTIES_FILE)
            if (!file.isFile || !file.canRead()) return emptyMap()
            val props = Properties()
            file.inputStream().use { props.load(it) }
            return props.stringPropertyNames().associateWith { key -> props.getProperty(key).orEmpty() }
        }
    }
}
