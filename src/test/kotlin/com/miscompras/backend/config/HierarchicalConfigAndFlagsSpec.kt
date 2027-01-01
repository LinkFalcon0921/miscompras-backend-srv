package com.miscompras.backend.config

import com.miscompras.backend.application.services.DefaultZeroKnowledgeGuard
import com.miscompras.backend.contracts.config.AppEnvironment
import com.miscompras.backend.contracts.config.BackendFeatureFlag
import com.miscompras.backend.contracts.config.ConfigValidationException
import com.miscompras.backend.contracts.config.DatabaseEngine
import com.miscompras.backend.contracts.config.DatabaseEngineConfig
import com.miscompras.backend.di.configModule
import com.miscompras.backend.di.sharedCoreModule
import com.miscompras.backend.flags.FlagQualifiers
import com.miscompras.core.contracts.ApiErrorCode
import com.miscompras.core.contracts.domain.EnvelopeValidator
import com.miscompras.core.contracts.domain.PolicyDecision
import com.miscompras.core.contracts.flags.ScopedFlagManager
import com.miscompras.core.models.DefaultEncryptionAlgorithms
import com.miscompras.core.models.EncryptedEnvelope
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import org.koin.core.qualifier.named
import org.koin.dsl.koinApplication

class HierarchicalConfigAndFlagsSpec :
    DescribeSpec({
        fun baseEnv(): Map<String, String> =
            mapOf(
                "APP_ENV" to "dev",
                "PORT" to "8080",
                "DB_ENGINE" to "turso",
                "DATABASE_URL" to "jdbc:sqlite:./dev.db",
                "CACHE_ENGINE" to "in-memory",
                "JWT_SECRET" to "super-secret-jwt-key-with-more-than-32-chars",
                "JWT_ISSUER" to "miscompras-dev",
                "JWT_AUDIENCE" to "miscompras-clients",
                "CORS_ALLOWED_ORIGINS" to "http://localhost:3000",
            )

        describe("DefaultHierarchicalConfigSource & DefaultEnvConfigLoader") {
            it("gives .properties strictly higher precedence than OS env vars and defaults") {
                val env =
                    baseEnv() +
                        mapOf(
                            "PORT" to "9000",
                            "E2EE_MAX_PAYLOAD_BYTES" to "8192",
                            "SERVER_FEATURE_E2EE_STRICT_AAD_REQUIRED" to "false",
                            "SERVER_FEATURE_BETA_SYNC" to "false",
                        )
                val props =
                    mapOf(
                        "server.port" to "7070",
                        "e2ee.maxPayloadBytes" to "2048",
                        "e2ee.allowedAlgorithms" to "XCHACHA20_POLY1305",
                        "media.maxBlobBytes" to "5242880",
                        "pagination.defaultPageSize" to "25",
                        "pagination.maxPageSize" to "100",
                        "e2ee.strictAadRequired" to "true",
                        "media.cloudBackupEnabled" to "true",
                        "server.feature.beta.sync" to "true",
                    )

                val source =
                    DefaultHierarchicalConfigSource(
                        propertiesMap = props,
                        envProvider = { key -> env[key] },
                        allEnvProvider = { env },
                    )
                val config = DefaultEnvConfigLoader(source).load()

                config.environment shouldBe AppEnvironment.DEV
                config.port shouldBe 7070
                config.database.engine shouldBe DatabaseEngine.TURSO_LIBSQL
                val turso = config.database.shouldBeInstanceOf<DatabaseEngineConfig.Turso>()
                turso.maxPoolSize shouldBe 1
                turso.enableWal.shouldBeTrue()
                turso.enforceForeignKeys.shouldBeTrue()
                config.redis.enabled.shouldBeFalse()

                config.envelopePolicy.maxPayloadBytes shouldBe 2048
                config.envelopePolicy.maxMediaBlobBytes shouldBe 5_242_880L
                config.envelopePolicy.allowedAlgorithms shouldBe setOf("XCHACHA20_POLY1305")
                config.pagination.defaultPageSize shouldBe 25
                config.pagination.maxPageSize shouldBe 100

                config.featureFlags[BackendFeatureFlag.E2EE_STRICT_AAD_REQUIRED.propertyKey.lowercase()] shouldBe true
                config.featureFlags[BackendFeatureFlag.CLOUD_MEDIA_BACKUP_ENABLED.propertyKey.lowercase()] shouldBe true
                config.featureFlags["beta.sync"] shouldBe true
            }

            it("wires core DefaultEnvelopeValidator with configured EnvelopePolicyConfig and rejects 1 GiB+ blobs") {
                val props =
                    mapOf(
                        "e2ee.maxPayloadBytes" to "2048",
                        "e2ee.allowedAlgorithms" to DefaultEncryptionAlgorithms.XCHACHA20_POLY1305,
                        "media.maxBlobBytes" to "1048576",
                        "e2ee.strictAadRequired" to "true",
                        "media.cloudBackupEnabled" to "true",
                    )
                val env = baseEnv()
                val config =
                    DefaultEnvConfigLoader(
                        DefaultHierarchicalConfigSource(props, { env[it] }, { env }),
                    ).load()

                val koin =
                    koinApplication {
                        modules(configModule(config), sharedCoreModule)
                    }.koin

                val validator = koin.get<EnvelopeValidator>()
                val backendFlags = koin.get<ScopedFlagManager>(named(FlagQualifiers.BACKEND_SCOPED_FLAGS))
                val guard = DefaultZeroKnowledgeGuard(validator, backendFlags)

                val validEnvelope =
                    EncryptedEnvelope(
                        keyVersion = 1,
                        algorithm = DefaultEncryptionAlgorithms.XCHACHA20_POLY1305,
                        nonce = "nonce-ok",
                        ciphertext = "cipher-ok",
                        byteLength = 2048,
                        schemaVersion = 1,
                        aad = "room-1:card-1",
                    )
                guard.validateEnvelope(validEnvelope).isAllowed.shouldBeTrue()
                guard.validateEnvelope(validEnvelope.copy(byteLength = 2049)).isAllowed.shouldBeFalse()
                guard.validateEnvelope(validEnvelope.copy(algorithm = DefaultEncryptionAlgorithms.AEAD_V1)).isAllowed.shouldBeFalse()
                guard.validateEnvelope(validEnvelope.copy(aad = null)).isAllowed.shouldBeFalse()

                val oneGiB = 1_073_741_824L
                val denied1GiB = guard.validateMediaUpload(oneGiB).shouldBeInstanceOf<PolicyDecision.Denied>()
                denied1GiB.errorCode shouldBe ApiErrorCode.PAYLOAD_BYTE_LIMIT_EXCEEDED
                val deniedMaxLong = guard.validateMediaUpload(Long.MAX_VALUE).shouldBeInstanceOf<PolicyDecision.Denied>()
                deniedMaxLong.errorCode shouldBe ApiErrorCode.PAYLOAD_BYTE_LIMIT_EXCEEDED
            }

            it("fails fast without ever leaking JWT_SECRET or DATABASE_PASSWORD in error messages") {
                val leakedSecret = "short-secret-123"
                val leakedPassword = "my-ultra-secret-db-pass"
                val badEnv =
                    mapOf(
                        "APP_ENV" to "production",
                        "DB_ENGINE" to "postgres",
                        "DATABASE_URL" to "invalid://url",
                        "DATABASE_USER" to "admin",
                        "DATABASE_PASSWORD" to leakedPassword,
                        "REDIS_URL" to "http://not-redis",
                        "JWT_SECRET" to leakedSecret,
                        "JWT_ISSUER" to "issuer",
                        "JWT_AUDIENCE" to "aud",
                        "CORS_ALLOWED_ORIGINS" to "*",
                    )
                val ex = shouldThrow<ConfigValidationException> { DefaultEnvConfigLoader { badEnv[it] }.load() }
                ex.message.orEmpty() shouldNotContain leakedSecret
                ex.message.orEmpty() shouldNotContain leakedPassword
            }
        }
    })
