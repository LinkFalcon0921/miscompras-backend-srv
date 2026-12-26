package com.miscompras.backend.infrastructure.db

import com.miscompras.backend.contracts.config.DatabaseEngine
import com.miscompras.backend.contracts.config.DatabaseEngineConfig
import com.miscompras.backend.contracts.health.HealthStatus
import com.miscompras.backend.contracts.persistence.TransactionMode
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.ints.shouldBeGreaterThanOrEqual
import io.kotest.matchers.shouldBe
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import java.nio.file.Files

class TursoDatabaseProviderSpec :
    DescribeSpec({
        describe("DefaultTursoDatabaseProvider (SQLite / Turso JDBC + Exposed 1.6.2 + Flyway)") {
            it("runs Flyway sqlite migrations, enforces WAL and foreign_keys PRAGMAs, and executes transactions") {
                val tempDir = Files.createTempDirectory("miscompras-turso-test")
                val dbFile = tempDir.resolve("turso_test.db").toAbsolutePath().toString()
                val config =
                    DatabaseEngineConfig.Turso(
                        primaryUrl = "file:$dbFile",
                        maxPoolSize = 1,
                        enableWal = true,
                        enforceForeignKeys = true,
                        busyTimeoutMs = 5_000L,
                    )

                val provider = DefaultTursoDatabaseProvider(config, ::DefaultFlywayMigrationRunner)
                try {
                    provider.engine shouldBe DatabaseEngine.TURSO_LIBSQL
                    provider.isInitialized().shouldBeFalse()

                    val report = provider.init()
                    report.engine shouldBe "turso"
                    report.migrationsApplied shouldBeGreaterThanOrEqual 1
                    provider.isInitialized().shouldBeTrue()

                    val health = provider.checkHealth()
                    health.status shouldBe HealthStatus.Healthy
                    health.isHealthy.shouldBeTrue()

                    val verification =
                        provider.execute(mode = TransactionMode.ReadWrite) {
                            val tx = TransactionManager.current()
                            val fkEnabled = tx.exec("PRAGMA foreign_keys;") { rs -> if (rs.next()) rs.getInt(1) else 0 } ?: 0
                            val journalMode = tx.exec("PRAGMA journal_mode;") { rs -> if (rs.next()) rs.getString(1) else "" } ?: ""
                            val foundation =
                                tx.exec("SELECT value FROM system_metadata WHERE key = 'schema_foundation';") { rs ->
                                    if (rs.next()) rs.getString(1) else null
                                }
                            Triple(fkEnabled, journalMode.lowercase(), foundation)
                        }

                    verification.first shouldBe 1
                    verification.second shouldBe "wal"
                    verification.third shouldBe "phase-1-sqlite"

                    // Regression: TransactionMode.ReadOnlyReplica must read cleanly on SQLite JDBC without SQLiteException
                    val readOnlyValue =
                        provider.execute(mode = TransactionMode.ReadOnlyReplica()) {
                            val tx = TransactionManager.current()
                            tx.exec("SELECT value FROM system_metadata WHERE key = 'schema_foundation';") { rs ->
                                if (rs.next()) rs.getString(1) else null
                            }
                        }
                    readOnlyValue shouldBe "phase-1-sqlite"
                } finally {
                    provider.close()
                    provider.isInitialized().shouldBeFalse()
                    tempDir.toFile().deleteRecursively()
                }
            }
        }
    })
