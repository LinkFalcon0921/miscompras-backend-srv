package com.miscompras.backend.contracts.persistence

import com.miscompras.backend.contracts.config.DatabaseEngineConfig

/**
 * Persistence execution driver mode.
 * [JDBC] is currently active; [R2DBC] is reserved for future non-blocking driver adoption.
 */
enum class DbAccessMode(
    val value: String,
    val isEnabled: Boolean,
) {
    JDBC("jdbc", isEnabled = true),
    R2DBC("r2dbc", isEnabled = false),
    ;

    companion object {
        fun fromString(raw: String): DbAccessMode =
            entries.firstOrNull { it.value.equals(raw.trim(), ignoreCase = true) }
                ?: throw IllegalArgumentException(
                    "Invalid DB_ACCESS_MODE='$raw'. Expected one of: ${entries.joinToString { it.value }} " +
                        "(active: ${entries.filter { it.isEnabled }.joinToString { it.value }}).",
                )
    }
}

/**
 * Uniform runtime handle returned by [DatabaseRuntimeFactory], owning the [DatabaseProvider]
 * and its [AutoCloseable] lifecycle for safe teardown in `ApplicationStopped`.
 */
interface DatabaseRuntimeHandle : AutoCloseable {
    val accessMode: DbAccessMode
    val provider: DatabaseProvider
}

/**
 * Factory/Builder contract decoupling database runtime creation (JDBC vs future R2DBC)
 * from Koin DI and application startup.
 */
interface DatabaseRuntimeFactory {
    fun create(
        config: DatabaseEngineConfig,
        accessMode: DbAccessMode = DbAccessMode.JDBC,
    ): DatabaseRuntimeHandle
}
