package com.miscompras.backend.config

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.miscompras.backend.contracts.config.ConfigValidationException
import com.miscompras.backend.contracts.config.DatabaseEngineConfig
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.slf4j.LoggerFactory

class DatabasePoolerConfigSpec :
    DescribeSpec({
        fun basePostgresEnv(
            databaseUrl: String = "jdbc:postgresql://localhost:5432/miscompras",
            flywayUrl: String? = null,
        ): Map<String, String> =
            buildMap {
                put("APP_ENV", "local")
                put("CORS_ALLOWED_ORIGINS", "http://localhost:3000")
                put("DATABASE_ENGINE", "POSTGRESQL")
                put("DATABASE_URL", databaseUrl)
                if (flywayUrl != null) {
                    put("FLYWAY_DATABASE_URL", flywayUrl)
                }
                put("DATABASE_USER", "miscompras")
                put("DATABASE_PASSWORD", "local-pass")
                put("REDIS_ENABLED", "false")
                put("JWT_MODE", "hmac")
                put("JWT_SECRET", "local-test-secret-with-at-least-32-bytes!!")
                put("JWT_ISSUER", "http://localhost:8080")
                put("JWT_AUDIENCE", "miscompras-clients")
            }

        describe("FLYWAY_DATABASE_URL fallback and validation") {
            it("falls back to DATABASE_URL when FLYWAY_DATABASE_URL is omitted") {
                val config = DefaultEnvConfigLoader { key -> basePostgresEnv()[key] }.load()
                val pg = config.database as DatabaseEngineConfig.Postgres

                pg.flywayUrl.shouldBeNull()
                pg.effectiveFlywayUrl shouldBe "jdbc:postgresql://localhost:5432/miscompras"
            }

            it("falls back to DATABASE_URL when FLYWAY_DATABASE_URL is blank") {
                val env = basePostgresEnv(flywayUrl = "   ")
                val config = DefaultEnvConfigLoader { key -> env[key] }.load()
                val pg = config.database as DatabaseEngineConfig.Postgres

                pg.flywayUrl.shouldBeNull()
                pg.effectiveFlywayUrl shouldBe "jdbc:postgresql://localhost:5432/miscompras"
            }

            it("uses dedicated FLYWAY_DATABASE_URL when provided") {
                val txUrl = "jdbc:postgresql://pooler.supabase.com:6543/postgres?prepareThreshold=0&sslmode=require"
                val sessionUrl = "jdbc:postgresql://pooler.supabase.com:5432/postgres?sslmode=require"
                val env = basePostgresEnv(databaseUrl = txUrl, flywayUrl = sessionUrl)

                val config = DefaultEnvConfigLoader { key -> env[key] }.load()
                val pg = config.database as DatabaseEngineConfig.Postgres

                pg.primaryUrl shouldBe txUrl
                pg.flywayUrl shouldBe sessionUrl
                pg.effectiveFlywayUrl shouldBe sessionUrl
            }

            it("rejects FLYWAY_DATABASE_URL with an invalid JDBC scheme") {
                val env = basePostgresEnv(flywayUrl = "postgresql://pooler.supabase.com:5432/postgres")

                val ex =
                    shouldThrow<ConfigValidationException> {
                        DefaultEnvConfigLoader { key -> env[key] }.load()
                    }
                ex.errors.any { it.contains("FLYWAY_DATABASE_URL") }.shouldBeTrue()
            }
        }

        describe("Transaction Pooler (:6543) prepareThreshold=0 detection") {
            it("detects :6543 URLs missing prepareThreshold=0") {
                listOf(
                    "jdbc:postgresql://aws-0.pooler.supabase.com:6543/postgres",
                    "jdbc:postgresql://aws-0.pooler.supabase.com:6543/postgres?sslmode=require",
                    "jdbc:postgresql://aws-0.pooler.supabase.com:6543/postgres?prepareThreshold=5",
                    "jdbc:postgresql://aws-0.pooler.supabase.com:6543/postgres?prepareThreshold=00",
                    "jdbc:postgresql://aws-0.pooler.supabase.com:6543",
                ).forEach { url ->
                    val pg = DatabaseEngineConfig.Postgres(primaryUrl = url, user = "u", password = "p")
                    pg.isTransactionPoolerWithoutPrepareThresholdZero().shouldBeTrue()
                }
            }

            it("does not flag :6543 URLs with prepareThreshold=0 or non-6543 ports") {
                listOf(
                    "jdbc:postgresql://aws-0.pooler.supabase.com:6543/postgres?prepareThreshold=0",
                    "jdbc:postgresql://aws-0.pooler.supabase.com:6543/postgres?sslmode=require&prepareThreshold=0",
                    "jdbc:postgresql://aws-0.pooler.supabase.com:6543/postgres?prepareThreshold=0&sslmode=require",
                    "jdbc:postgresql://aws-0.pooler.supabase.com:5432/postgres",
                    "jdbc:postgresql://localhost:65432/postgres",
                ).forEach { url ->
                    val pg = DatabaseEngineConfig.Postgres(primaryUrl = url, user = "u", password = "p")
                    pg.isTransactionPoolerWithoutPrepareThresholdZero().shouldBeFalse()
                }
            }

            it("logs a WARN without failing startup when DATABASE_URL uses :6543 without prepareThreshold=0") {
                val logger = LoggerFactory.getLogger(DefaultEnvConfigLoader::class.java) as Logger
                val appender = ListAppender<ILoggingEvent>().apply { start() }
                logger.addAppender(appender)
                try {
                    val env = basePostgresEnv(databaseUrl = "jdbc:postgresql://aws-0.pooler.supabase.com:6543/postgres?sslmode=require")
                    DefaultEnvConfigLoader { key -> env[key] }.load()

                    val warnings = appender.list.filter { it.level == Level.WARN }
                    warnings.shouldNotBeEmpty()
                    warnings.first().formattedMessage shouldContain "prepareThreshold=0"
                } finally {
                    logger.detachAppender(appender)
                }
            }

            it("does not log a WARN when DATABASE_URL uses :6543 with prepareThreshold=0") {
                val logger = LoggerFactory.getLogger(DefaultEnvConfigLoader::class.java) as Logger
                val appender = ListAppender<ILoggingEvent>().apply { start() }
                logger.addAppender(appender)
                try {
                    val env =
                        basePostgresEnv(
                            databaseUrl = "jdbc:postgresql://aws-0.pooler.supabase.com:6543/postgres?sslmode=require&prepareThreshold=0",
                        )
                    DefaultEnvConfigLoader { key -> env[key] }.load()

                    val warnings = appender.list.filter { it.level == Level.WARN }
                    warnings.shouldBeEmpty()
                } finally {
                    logger.detachAppender(appender)
                }
            }
        }
    })
