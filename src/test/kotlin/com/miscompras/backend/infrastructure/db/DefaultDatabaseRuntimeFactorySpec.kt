package com.miscompras.backend.infrastructure.db

import com.miscompras.backend.config.DefaultEnvConfigLoader
import com.miscompras.backend.contracts.config.ConfigSource
import com.miscompras.backend.contracts.config.ConfigValidationException
import com.miscompras.backend.contracts.config.DatabaseEngine
import com.miscompras.backend.contracts.config.DatabaseEngineConfig
import com.miscompras.backend.contracts.persistence.DbAccessMode
import com.miscompras.backend.contracts.persistence.MigrationReport
import com.miscompras.backend.contracts.persistence.MigrationRunner
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

class DefaultDatabaseRuntimeFactorySpec :
    DescribeSpec({
        val factory =
            DefaultDatabaseRuntimeFactory { _ ->
                object : MigrationRunner {
                    override fun migrate(engine: DatabaseEngine): MigrationReport =
                        MigrationReport(engine = engine.value, migrationsApplied = 0, currentSchemaVersion = "2")
                }
            }

        describe("DefaultDatabaseRuntimeFactory") {
            it("defaults to JDBC and creates an AutoCloseable DatabaseRuntimeHandle") {
                val handle =
                    factory.create(
                        config = DatabaseEngineConfig.Turso(primaryUrl = "jdbc:sqlite::memory:"),
                    )
                handle.accessMode shouldBe DbAccessMode.JDBC
                handle.provider.engine shouldBe DatabaseEngine.TURSO_LIBSQL
                handle.close()
            }

            it("fails fast with ConfigValidationException when R2DBC is requested") {
                val ex =
                    shouldThrow<ConfigValidationException> {
                        factory.create(
                            config = DatabaseEngineConfig.Turso(primaryUrl = "jdbc:sqlite::memory:"),
                            accessMode = DbAccessMode.R2DBC,
                        )
                    }
                ex.errors.joinToString() shouldContain "r2dbc"
                ex.errors.joinToString() shouldContain "jdbc"
            }
        }

        describe("DB_ACCESS_MODE fail-fast config loading") {
            fun baseEnv(extra: Map<String, String> = emptyMap()): ConfigSource =
                object : ConfigSource {
                    private val values =
                        mapOf(
                            "APP_ENV" to "local",
                            "PORT" to "8080",
                            "DATABASE_URL" to "jdbc:sqlite::memory:",
                            "JWT_MODE" to "hmac",
                            "JWT_SECRET" to "0123456789abcdef0123456789abcdef",
                            "JWT_ISSUER" to "miscompras-local",
                            "JWT_AUDIENCE" to "miscompras-mobile",
                            "CORS_ALLOWED_ORIGINS" to "http://localhost:3000",
                        ) + extra

                    override fun get(
                        propertyKey: String,
                        envKey: String,
                    ): String? = values[envKey] ?: values[propertyKey]
                }

            it("defaults to DbAccessMode.JDBC when DB_ACCESS_MODE is omitted") {
                val config = DefaultEnvConfigLoader(baseEnv()).load()
                config.dbAccessMode shouldBe DbAccessMode.JDBC
                config.toString() shouldContain "dbAccessMode=JDBC"
            }

            it("rejects DB_ACCESS_MODE=r2dbc fail-fast with ConfigValidationException") {
                val ex =
                    shouldThrow<ConfigValidationException> {
                        DefaultEnvConfigLoader(baseEnv(mapOf("DB_ACCESS_MODE" to "r2dbc"))).load()
                    }
                ex.errors.joinToString() shouldContain "DB_ACCESS_MODE='r2dbc'"
            }

            it("rejects invalid DB_ACCESS_MODE values fail-fast with ConfigValidationException") {
                val ex =
                    shouldThrow<ConfigValidationException> {
                        DefaultEnvConfigLoader(baseEnv(mapOf("DB_ACCESS_MODE" to "cassandra"))).load()
                    }
                ex.errors.joinToString() shouldContain "Invalid DB_ACCESS_MODE='cassandra'"
            }
        }
    })
