package com.miscompras.backend.contracts

import com.miscompras.backend.contracts.config.AppConfig
import com.miscompras.backend.contracts.config.AppEnvironment
import com.miscompras.backend.contracts.config.CacheEngineConfig
import com.miscompras.backend.contracts.config.CorsConfig
import com.miscompras.backend.contracts.config.DatabaseEngineConfig
import com.miscompras.backend.contracts.config.JwtConfig
import com.miscompras.backend.contracts.config.RateLimitConfig
import com.miscompras.backend.contracts.config.SecurityConfig
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain

class ConfigContractsSpec :
    DescribeSpec({
        val validSecret = "s".repeat(32)
        val validJwt = JwtConfig(secret = validSecret, issuer = "miscompras-api", audience = "miscompras-clients")
        val validCors = CorsConfig(allowedOrigins = listOf("https://app.miscompras.com"))
        val validDb = DatabaseEngineConfig.Turso(primaryUrl = "jdbc:sqlite:./dev.db")
        val validCache = CacheEngineConfig.InMemory()

        describe("JwtConfig fail-fast invariants") {
            it("applies secure defaults and validates secret byte length without leaking secrets") {
                validJwt.realm shouldBe JwtConfig.DEFAULT_REALM
                validJwt.expirationSeconds shouldBe JwtConfig.DEFAULT_EXPIRATION_SECONDS
                validJwt.leewaySeconds shouldBe JwtConfig.DEFAULT_LEEWAY_SECONDS

                val shortSecret = "too-short-secret-123"
                val ex =
                    shouldThrow<IllegalArgumentException> {
                        JwtConfig(secret = shortSecret, issuer = "iss", audience = "aud")
                    }
                ex.message.orEmpty() shouldNotContain shortSecret

                shouldThrow<IllegalArgumentException> {
                    JwtConfig(secret = validSecret, issuer = " ", audience = "aud")
                }
                shouldThrow<IllegalArgumentException> {
                    JwtConfig(secret = validSecret, issuer = "iss", audience = "")
                }
                shouldThrow<IllegalArgumentException> {
                    JwtConfig(secret = validSecret, issuer = "iss", audience = "aud", realm = " ")
                }
                shouldThrow<IllegalArgumentException> {
                    JwtConfig(secret = validSecret, issuer = "iss", audience = "aud", expirationSeconds = 0L)
                }
                shouldThrow<IllegalArgumentException> {
                    JwtConfig(secret = validSecret, issuer = "iss", audience = "aud", leewaySeconds = -1L)
                }
                shouldThrow<IllegalArgumentException> {
                    JwtConfig(secret = validSecret, issuer = "iss", audience = "aud", leewaySeconds = 6L)
                }
            }
        }

        describe("CorsConfig, RateLimitConfig, SecurityConfig, and AppConfig") {
            it("enforces non-empty CORS origins and blocks wildcard '*' in production") {
                shouldThrow<IllegalArgumentException> {
                    CorsConfig(allowedOrigins = emptyList())
                }
                shouldThrow<IllegalArgumentException> {
                    CorsConfig(allowedOrigins = listOf(" "))
                }

                shouldThrow<IllegalArgumentException> {
                    AppConfig(
                        environment = AppEnvironment.PRODUCTION,
                        port = 8080,
                        logLevel = "INFO",
                        database = validDb,
                        cache = validCache,
                        jwt = validJwt,
                        cors = CorsConfig(allowedOrigins = listOf("*")),
                        rateLimit = RateLimitConfig(),
                    )
                }
            }

            it("validates RateLimitConfig bounds and exposes SecurityConfig aggregate on AppConfig") {
                val defaults = RateLimitConfig()
                defaults.defaultRequestsPerMinute shouldBe RateLimitConfig.DEFAULT_API_RPM
                defaults.authRequestsPerMinute shouldBe RateLimitConfig.DEFAULT_AUTH_RPM
                defaults.mutationsRequestsPerMinute shouldBe RateLimitConfig.DEFAULT_MUTATIONS_RPM
                defaults.publicBootstrapRequestsPerMinute shouldBe RateLimitConfig.DEFAULT_PUBLIC_BOOTSTRAP_RPM
                defaults.refillPeriodSeconds shouldBe RateLimitConfig.DEFAULT_REFILL_PERIOD_SECONDS

                shouldThrow<IllegalArgumentException> { RateLimitConfig(defaultRequestsPerMinute = 0) }
                shouldThrow<IllegalArgumentException> { RateLimitConfig(authRequestsPerMinute = 0) }
                shouldThrow<IllegalArgumentException> { RateLimitConfig(mutationsRequestsPerMinute = 0) }
                shouldThrow<IllegalArgumentException> { RateLimitConfig(publicBootstrapRequestsPerMinute = 0) }
                shouldThrow<IllegalArgumentException> { RateLimitConfig(refillPeriodSeconds = 0L) }

                val appConfig =
                    AppConfig(
                        environment = AppEnvironment.LOCAL,
                        port = 8080,
                        logLevel = "INFO",
                        database = validDb,
                        cache = validCache,
                        jwt = validJwt,
                        cors = CorsConfig(allowedOrigins = listOf("http://localhost:3000"), trustForwardedHeaders = false),
                        rateLimit = defaults,
                    )
                val security: SecurityConfig = appConfig.security
                security.jwt shouldBe validJwt
                security.cors shouldBe appConfig.cors
                security.rateLimit shouldBe defaults
                security.trustForwardedHeaders.shouldBeFalse()
                validCors.trustForwardedHeaders.shouldBeTrue()
            }
        }
    })
