package com.miscompras.backend.auth

import com.miscompras.backend.application.services.DefaultAnonymousSessionCleanupJob
import com.miscompras.backend.application.services.DefaultAnonymousSessionTtlPolicy
import com.miscompras.backend.config.DefaultEnvConfigLoader
import com.miscompras.backend.contracts.auth.AnonymousSessionRecord
import com.miscompras.backend.contracts.common.ClockProvider
import com.miscompras.backend.contracts.config.AnonymousAuthConfig
import com.miscompras.backend.contracts.config.ConfigValidationException
import com.miscompras.backend.contracts.config.DatabaseEngineConfig
import com.miscompras.backend.contracts.persistence.DbAccessMode
import com.miscompras.backend.contracts.persistence.TransactionMode
import com.miscompras.backend.contracts.persistence.TransactionRunner
import com.miscompras.backend.contracts.security.AuthProviderKind
import com.miscompras.backend.contracts.security.AuthenticatedPrincipalPayload
import com.miscompras.backend.contracts.security.TokenVerificationResult
import com.miscompras.backend.contracts.security.TokenVerifier
import com.miscompras.backend.infrastructure.auth.DefaultAuthProviderManager
import com.miscompras.backend.infrastructure.auth.LocalHmacAuthStrategy
import com.miscompras.backend.infrastructure.auth.RauthyJwksAuthStrategy
import com.miscompras.backend.infrastructure.db.DefaultDatabaseRuntimeFactory
import com.miscompras.backend.infrastructure.db.DefaultFlywayMigrationRunner
import com.miscompras.backend.infrastructure.db.repositories.DefaultDeviceBindingStore
import com.miscompras.backend.infrastructure.db.repositories.DefaultSqlExceptionMapper
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.nio.file.Files

class AnonymousHardeningAndAuthManagerSpec :
    DescribeSpec({
        describe("DefaultAnonymousSessionTtlPolicy") {
            val policy = DefaultAnonymousSessionTtlPolicy()
            val baseNow = 1_700_000_000_000L

            it("calculates 24h and 72h expiration uniformly, checks expiry, and computes warning threshold") {
                val exp24 = policy.calculateExpiresAtEpochMs(ttlHours = 24, nowEpochMs = baseNow)
                exp24 shouldBe baseNow + 24L * 3_600_000L

                val exp72 = policy.calculateExpiresAtEpochMs(ttlHours = 72, nowEpochMs = baseNow)
                exp72 shouldBe baseNow + 72L * 3_600_000L

                policy.isExpired(exp72, baseNow) shouldBe false
                policy.isExpired(exp72, exp72) shouldBe true
                policy.isExpired(exp72, exp72 + 1L) shouldBe true

                policy.warningThresholdEpochMs(exp72, leadHours = 1) shouldBe exp72 - 3_600_000L
            }

            it("rejects TTL <= 0 or > 72 and negative leadHours") {
                shouldThrow<IllegalArgumentException> { policy.calculateExpiresAtEpochMs(0, baseNow) }
                shouldThrow<IllegalArgumentException> { policy.calculateExpiresAtEpochMs(-5, baseNow) }
                shouldThrow<IllegalArgumentException> { policy.calculateExpiresAtEpochMs(73, baseNow) }
                shouldThrow<IllegalArgumentException> { policy.warningThresholdEpochMs(baseNow, -1) }
            }
        }

        describe("DefaultAnonymousSessionCleanupJob (SQLite V4)") {
            it("purges expired and retention-elapsed revoked sessions while preserving active sessions and closing cleanly") {
                val tempDb = Files.createTempFile("anon-cleanup-job-", ".db").toAbsolutePath().toString()
                val runtime =
                    DefaultDatabaseRuntimeFactory { ds -> DefaultFlywayMigrationRunner(ds) }
                        .create(
                            config = DatabaseEngineConfig.Turso(primaryUrl = "jdbc:sqlite:$tempDb", maxPoolSize = 1),
                            accessMode = DbAccessMode.JDBC,
                        )
                try {
                    val report = runtime.provider.init()
                    report.currentSchemaVersion shouldBe "4"
                    val txRunner = runtime.provider as TransactionRunner

                    val store = DefaultDeviceBindingStore(DefaultSqlExceptionMapper())
                    val now = 1_700_000_000_000L
                    val active =
                        AnonymousSessionRecord(
                            id = "sess-active",
                            deviceHash = "dev-active",
                            userId = "u-active",
                            refreshTokenHash = "rt-active",
                            createdAtEpochMs = now - 10_000L,
                            updatedAtEpochMs = now - 10_000L,
                            expiresAtEpochMs = now + 3_600_000L,
                        )
                    val expired =
                        AnonymousSessionRecord(
                            id = "sess-expired",
                            deviceHash = "dev-expired",
                            userId = "u-expired",
                            refreshTokenHash = "rt-expired",
                            createdAtEpochMs = now - 100_000L,
                            updatedAtEpochMs = now - 100_000L,
                            expiresAtEpochMs = now - 1_000L,
                        )
                    val oldRevoked =
                        AnonymousSessionRecord(
                            id = "sess-revoked-old",
                            deviceHash = "dev-revoked-old",
                            userId = "u-revoked-old",
                            refreshTokenHash = "rt-revoked-old",
                            createdAtEpochMs = now - 200_000L,
                            updatedAtEpochMs = now - 100_000L,
                            expiresAtEpochMs = now + 3_600_000L,
                            revokedAtEpochMs = now - 100_000L,
                        )

                    txRunner.execute(TransactionMode.ReadWrite) {
                        store.create(active)
                        store.create(expired)
                        store.create(oldRevoked)
                    }

                    val clock =
                        object : ClockProvider {
                            override fun nowEpochMillis(): Long = now

                            override fun nowIsoUtc(): String = "2026-12-27T00:00:00Z"
                        }
                    val job =
                        DefaultAnonymousSessionCleanupJob(
                            transactionRunner = txRunner,
                            deviceBindingStore = store,
                            anonymousAuthConfig =
                                AnonymousAuthConfig(
                                    cleanupIntervalSeconds = 60L,
                                    revokedRetentionSeconds = 60L,
                                ),
                            clockProvider = clock,
                        )
                    job.start()
                    val purged = job.runCleanupOnce()
                    purged shouldBe 2
                    job.close()

                    txRunner.execute(TransactionMode.ReadWrite) {
                        store.findByRefreshTokenHash("rt-active").shouldNotBeNull()
                        store.findByRefreshTokenHash("rt-expired").shouldBeNull()
                        store.findByRefreshTokenHash("rt-revoked-old").shouldBeNull()
                    }
                } finally {
                    runtime.close()
                }
            }
        }

        describe("DefaultAuthProviderManager and AUTH_PROVIDER fail-fast config") {
            fun stubVerifier(
                realmName: String,
                userId: String,
            ): TokenVerifier =
                object : TokenVerifier {
                    override val realm: String = realmName

                    override fun verifyToken(token: String): TokenVerificationResult =
                        TokenVerificationResult.Valid(
                            AuthenticatedPrincipalPayload(userId = userId, tokenId = "jti-$userId"),
                        )
                }

            it("routes LOCAL_HMAC and RAUTHY_JWKS strategies and rejects SUPABASE fail-fast") {
                val hmacStrategy = LocalHmacAuthStrategy(stubVerifier("hmac-realm", "hmac-user"))
                val jwksStrategy = RauthyJwksAuthStrategy(stubVerifier("jwks-realm", "jwks-user"))

                val hmacManager =
                    DefaultAuthProviderManager(
                        activeKind = AuthProviderKind.LOCAL_HMAC,
                        strategies = listOf(hmacStrategy, jwksStrategy),
                    )
                hmacManager.activeKind shouldBe AuthProviderKind.LOCAL_HMAC
                hmacManager.activeStrategy.realm shouldBe "hmac-realm"
                (hmacManager.verifyToken("t1") as TokenVerificationResult.Valid).principal.userId shouldBe "hmac-user"
                hmacManager.checkHealth().isHealthy shouldBe true

                val jwksManager =
                    DefaultAuthProviderManager(
                        activeKind = AuthProviderKind.RAUTHY_JWKS,
                        strategies = listOf(hmacStrategy, jwksStrategy),
                    )
                jwksManager.activeKind shouldBe AuthProviderKind.RAUTHY_JWKS
                (jwksManager.verifyToken("t2") as TokenVerificationResult.Valid).principal.userId shouldBe "jwks-user"

                shouldThrow<ConfigValidationException> {
                    DefaultAuthProviderManager(
                        activeKind = AuthProviderKind.SUPABASE,
                        strategies = listOf(hmacStrategy, jwksStrategy),
                    )
                }
            }

            it("validates AUTH_PROVIDER fail-fast in DefaultEnvConfigLoader without requiring inactive provider vars") {
                val base =
                    mapOf(
                        "APP_ENV" to "dev",
                        "PORT" to "8080",
                        "DATABASE_URL" to "jdbc:sqlite::memory:",
                        "JWT_ISSUER" to "miscompras-test",
                        "JWT_AUDIENCE" to "miscompras-clients",
                        "CORS_ALLOWED_ORIGINS" to "http://localhost:3000",
                    )

                // RAUTHY_JWKS works without JWT_SECRET
                val rauthyCfg =
                    DefaultEnvConfigLoader {
                        (
                            base +
                                mapOf(
                                    "AUTH_PROVIDER" to "rauthy_jwks",
                                    "JWT_JWKS_URL" to "https://auth.example.com/certs",
                                )
                        )[it]
                    }.load()
                rauthyCfg.authProvider shouldBe AuthProviderKind.RAUTHY_JWKS

                // Missing JWT_JWKS_URL when AUTH_PROVIDER=rauthy_jwks fails fast
                shouldThrow<ConfigValidationException> {
                    DefaultEnvConfigLoader { (base + mapOf("AUTH_PROVIDER" to "rauthy_jwks"))[it] }.load()
                }

                // SUPABASE fails fast
                val supaEx =
                    shouldThrow<ConfigValidationException> {
                        DefaultEnvConfigLoader {
                            (
                                base +
                                    mapOf(
                                        "AUTH_PROVIDER" to "supabase",
                                        "JWT_SECRET" to "01234567890123456789012345678901",
                                    )
                            )[it]
                        }.load()
                    }
                supaEx.message.orEmpty() shouldContain "supabase"
            }
        }
    })
