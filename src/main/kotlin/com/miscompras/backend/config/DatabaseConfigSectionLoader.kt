package com.miscompras.backend.config

import com.miscompras.backend.contracts.config.DatabaseEngine
import com.miscompras.backend.contracts.config.DatabaseEngineConfig
import com.miscompras.backend.contracts.persistence.DbAccessMode
import org.slf4j.LoggerFactory

internal object DatabaseConfigSectionLoader {
    private val logger = LoggerFactory.getLogger(DefaultEnvConfigLoader::class.java)

    fun loadAccessMode(ctx: ConfigParsingContext): DbAccessMode {
        val raw = ctx.get("db.accessMode", "DB_ACCESS_MODE") ?: DbAccessMode.JDBC.value
        val parsed =
            runCatching { DbAccessMode.fromString(raw) }
                .onFailure { ctx.errors += it.message ?: "Invalid DB_ACCESS_MODE" }
                .getOrNull()
        if (parsed == DbAccessMode.R2DBC) {
            ctx.errors +=
                "DB_ACCESS_MODE='r2dbc' is reserved for future non-blocking driver support " +
                "and is not enabled yet. Active modes: ${DbAccessMode.JDBC.value}."
        }
        return parsed ?: DbAccessMode.JDBC
    }

    fun load(ctx: ConfigParsingContext): DatabaseEngineConfig? {
        val databaseUrl = ctx.requireNonBlank("db.url", "DATABASE_URL")
        val inferredEngine =
            if (databaseUrl.startsWith("jdbc:postgresql://", ignoreCase = true)) {
                "postgres"
            } else {
                "turso"
            }
        val dbEngineRaw = ctx.get("db.engine", "DB_ENGINE") ?: inferredEngine
        val dbEngine =
            runCatching { DatabaseEngine.fromString(dbEngineRaw) }
                .onFailure { ctx.errors += it.message ?: "Invalid DB_ENGINE" }
                .getOrNull()

        return when (dbEngine) {
            DatabaseEngine.TURSO_LIBSQL -> {
                val maxPoolSize =
                    ctx.parseInt(
                        "db.turso.maxPoolSize",
                        "DB_TURSO_MAX_POOL_SIZE",
                        default = 1,
                        min = 1,
                        max = 10,
                    )
                val enableWal =
                    ctx.parseStrictBoolean(
                        "db.turso.enableWal",
                        "DB_TURSO_ENABLE_WAL",
                        default = true,
                    )
                val enforceForeignKeys =
                    ctx.parseStrictBoolean(
                        "db.turso.enforceForeignKeys",
                        "DB_TURSO_ENFORCE_FOREIGN_KEYS",
                        default = true,
                    )
                val busyTimeoutMs =
                    ctx.parseLong(
                        "db.turso.busyTimeoutMs",
                        "DB_TURSO_BUSY_TIMEOUT_MS",
                        default = DatabaseEngineConfig.Turso.DEFAULT_BUSY_TIMEOUT_MS,
                        min = 0L,
                    )
                val embeddedReplicaPath =
                    ctx.get("db.turso.embeddedReplicaPath", "TURSO_EMBEDDED_REPLICA_PATH")?.trim()?.takeIf {
                        it.isNotEmpty()
                    }
                val syncIntervalSeconds =
                    ctx.parseLong(
                        "db.turso.syncIntervalSeconds",
                        "TURSO_SYNC_INTERVAL_SECONDS",
                        default = 30L,
                        min = 1L,
                    )
                val authToken = ctx.get("db.turso.authToken", "TURSO_AUTH_TOKEN")
                if (databaseUrl.isNotEmpty()) {
                    DatabaseEngineConfig.Turso(
                        primaryUrl = databaseUrl,
                        authToken = authToken,
                        embeddedReplicaPath = embeddedReplicaPath,
                        syncIntervalSeconds = syncIntervalSeconds,
                        maxPoolSize = maxPoolSize,
                        enableWal = enableWal,
                        enforceForeignKeys = enforceForeignKeys,
                        busyTimeoutMs = busyTimeoutMs,
                    )
                } else {
                    null
                }
            }

            DatabaseEngine.POSTGRESQL -> {
                val dbUser = ctx.requireNonBlank("db.user", "DATABASE_USER")
                val dbPassword = ctx.requireNonBlank("db.password", "DATABASE_PASSWORD")
                val flywayUrl =
                    ctx
                        .get("db.flywayUrl", "FLYWAY_DATABASE_URL")
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() }
                val readReplicas =
                    (ctx.get("db.readReplicaUrls", "DATABASE_READ_REPLICA_URLS") ?: "")
                        .split(",")
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                val maxPoolSize =
                    ctx.parseInt(
                        "db.postgres.maxPoolSize",
                        "DB_POSTGRES_MAX_POOL_SIZE",
                        default = DatabaseEngineConfig.Postgres.DEFAULT_POSTGRES_POOL_SIZE,
                        min = 1,
                        max = 100,
                    )
                if (databaseUrl.isNotEmpty() && !databaseUrl.startsWith("jdbc:postgresql://")) {
                    ctx.errors += "Invalid DATABASE_URL for PostgreSQL. Must start with 'jdbc:postgresql://'."
                }
                if (flywayUrl != null && !flywayUrl.startsWith("jdbc:postgresql://")) {
                    ctx.errors += "Invalid FLYWAY_DATABASE_URL for PostgreSQL. Must start with 'jdbc:postgresql://'."
                }
                if (databaseUrl.isNotEmpty() &&
                    dbUser.isNotEmpty() &&
                    dbPassword.isNotEmpty() &&
                    databaseUrl.startsWith("jdbc:postgresql://") &&
                    (flywayUrl == null || flywayUrl.startsWith("jdbc:postgresql://"))
                ) {
                    DatabaseEngineConfig
                        .Postgres(
                            primaryUrl = databaseUrl,
                            user = dbUser,
                            password = dbPassword,
                            readReplicaUrls = readReplicas,
                            maxPoolSize = maxPoolSize,
                            flywayUrl = flywayUrl,
                        ).also { pg ->
                            if (pg.primaryUrl.contains(":6543") &&
                                !pg.primaryUrl.contains("prepareThreshold=0")
                            ) {
                                logger.warn(
                                    "DATABASE_URL targets port 6543 (Supavisor transaction pooler) without " +
                                        "'prepareThreshold=0'; add '?prepareThreshold=0' to prevent prepared-statement " +
                                        "collisions with Supavisor.",
                                )
                            }
                        }
                } else {
                    null
                }
            }

            null -> null
        }
    }
}
