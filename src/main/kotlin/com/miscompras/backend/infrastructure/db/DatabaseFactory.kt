package com.miscompras.backend.infrastructure.db

import org.jetbrains.exposed.v1.jdbc.Database

/**
 * Port for database lifecycle, migrations, Exposed connection, and health verification.
 */
interface DatabaseFactory : AutoCloseable {
    fun init(): Database

    suspend fun isHealthy(): Boolean
}
