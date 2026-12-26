package com.miscompras.backend.contracts.config

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

class DatabaseEngineSpec :
    DescribeSpec({
        describe("DatabaseEngine.fromEnv and DatabaseConfig") {
            it("defaults to POSTGRESQL when env value is null or blank") {
                DatabaseEngine.fromEnv(null) shouldBe DatabaseEngine.POSTGRESQL
                DatabaseEngine.fromEnv("   ") shouldBe DatabaseEngine.POSTGRESQL
            }

            it("parses POSTGRESQL, TURSO, TURSOSQL, TURSO_LIBSQL, and SQLITE aliases case-insensitively") {
                DatabaseEngine.fromEnv("POSTGRESQL") shouldBe DatabaseEngine.POSTGRESQL
                DatabaseEngine.fromEnv("postgres") shouldBe DatabaseEngine.POSTGRESQL
                DatabaseEngine.fromEnv("TURSO") shouldBe DatabaseEngine.TURSO_LIBSQL
                DatabaseEngine.fromEnv("TURSOSQL") shouldBe DatabaseEngine.TURSO_LIBSQL
                DatabaseEngine.fromEnv("TURSO_LIBSQL") shouldBe DatabaseEngine.TURSO_LIBSQL
                DatabaseEngine.fromEnv("turso") shouldBe DatabaseEngine.TURSO_LIBSQL
                DatabaseEngine.fromEnv("SQLITE") shouldBe DatabaseEngine.TURSO_LIBSQL
                DatabaseEngine.fromEnv("sqlite") shouldBe DatabaseEngine.TURSO_LIBSQL
            }

            it("fails fast with clear message on unsupported engine value") {
                val ex =
                    shouldThrow<IllegalArgumentException> {
                        DatabaseEngine.fromEnv("mysql")
                    }
                ex.message shouldContain "DATABASE_ENGINE"
                ex.message shouldContain "POSTGRESQL"
            }

            it("supports unified DatabaseConfig alias for both engines") {
                val pg: DatabaseConfig =
                    DatabaseEngineConfig.Postgres(
                        primaryUrl = "jdbc:postgresql://localhost:5432/miscompras",
                        user = "miscompras",
                        password = "secret",
                    )
                val sqlite: DatabaseConfig =
                    DatabaseEngineConfig.Turso(
                        primaryUrl = "jdbc:sqlite:./test.db",
                    )
                pg.engine shouldBe DatabaseEngine.POSTGRESQL
                sqlite.engine shouldBe DatabaseEngine.TURSO_LIBSQL
            }
        }
    })
