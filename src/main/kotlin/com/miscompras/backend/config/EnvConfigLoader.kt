package com.miscompras.backend.config

/**
 * Fail-fast configuration loader port.
 * Validates all required runtime environment variables before server startup.
 */
interface EnvConfigLoader {
    fun load(): AppConfig
}
