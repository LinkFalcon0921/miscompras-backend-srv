package com.miscompras.backend.contracts.common

import com.miscompras.backend.contracts.config.AppConfig
import com.miscompras.backend.contracts.config.AppEnvironment
import com.miscompras.backend.contracts.config.CorsConfig
import com.miscompras.backend.contracts.config.DatabaseEngineConfig
import com.miscompras.backend.contracts.config.FeatureFlagRuntimeConfig
import com.miscompras.backend.contracts.config.FlagProviderKind
import com.miscompras.backend.contracts.config.JwtConfig
import com.miscompras.backend.contracts.config.JwtMode
import com.miscompras.backend.contracts.config.RateLimitConfig
import com.miscompras.backend.contracts.config.RedisConfig
import com.miscompras.backend.contracts.config.UnleashSdkConfig
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain

class SafeObjectLogFormatterSpec :
    DescribeSpec({
        describe("SafeObjectLogFormatter (CoR + Strategy) and ConfigContracts toString()") {
            it("redacts passwords, secrets, tokens, URL credentials, and Bearer/JWT values") {
                val jwt = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJ1MSJ9.sig123"
                val formatted =
                    SafeObjectLogFormatter.format(
                        "SampleConfig",
                        "password" to "db-pass-secret",
                        "redisUri" to "rediss://default:valkey-pass@valkey.internal:6379",
                        "authHeader" to "Bearer top-secret-bearer",
                        "rawToken" to jwt,
                        "environment" to "production",
                    )

                formatted shouldNotContain "db-pass-secret"
                formatted shouldNotContain "valkey-pass"
                formatted shouldNotContain "top-secret-bearer"
                formatted shouldNotContain jwt
                formatted shouldContain "password=***"
                formatted shouldContain "rediss://***:***@valkey.internal:6379"
                formatted shouldContain "environment=production"
            }

            it(
                "never leaks real secrets in AppConfig, DatabaseEngineConfig, RedisConfig, JwtConfig, or FeatureFlagRuntimeConfig toString()",
            ) {
                val dbPass = "ultra-secret-postgres-pass"
                val tursoToken = "turso-secret-token-xyz"
                val redisUri = "rediss://:redis-secret-pass@redis.internal:6379"
                val jwtSecret = "jwt-hmac-secret-at-least-32-bytes-long!"
                val unleashToken = "unleash-secret-api-token-999"
                val bootstrapSecret = "backend-bootstrap-secret-111"

                val turso = DatabaseEngineConfig.Turso(primaryUrl = "jdbc:sqlite:local.db", authToken = tursoToken)
                turso.toString() shouldNotContain tursoToken

                val pg =
                    DatabaseEngineConfig.Postgres(
                        primaryUrl = "jdbc:postgresql://db.internal:5432/app",
                        user = "appuser",
                        password = dbPass,
                    )
                pg.toString() shouldNotContain dbPass

                val redis = RedisConfig(enabled = true, uri = redisUri)
                redis.toString() shouldNotContain "redis-secret-pass"

                val jwt = JwtConfig(mode = JwtMode.HMAC, secret = jwtSecret, issuer = "iss", audience = "aud")
                jwt.toString() shouldNotContain jwtSecret

                val runtime =
                    FeatureFlagRuntimeConfig(
                        clientProviders = listOf(FlagProviderKind.UNLEASH, FlagProviderKind.ENV),
                        serverProviders = listOf(FlagProviderKind.UNLEASH, FlagProviderKind.ENV),
                        clientUnleash =
                            UnleashSdkConfig(
                                enabled = true,
                                apiUrl = "https://unleash-client.internal/api/",
                                apiToken = unleashToken,
                            ),
                        serverUnleash =
                            UnleashSdkConfig(
                                enabled = true,
                                apiUrl = "https://unleash-server.internal/api/",
                                apiToken = unleashToken,
                            ),
                        backendBootstrapSecrets = listOf(bootstrapSecret),
                    )
                runtime.toString() shouldNotContain unleashToken
                runtime.toString() shouldNotContain bootstrapSecret

                val appConfig =
                    AppConfig(
                        environment = AppEnvironment.STAGING,
                        port = 8080,
                        logLevel = "INFO",
                        database = pg,
                        redis = redis,
                        jwt = jwt,
                        cors = CorsConfig(listOf("https://app.example.com")),
                        rateLimit = RateLimitConfig(),
                        backendBootstrapSecret = bootstrapSecret,
                        featureFlagRuntime = runtime,
                    )
                val dumped = appConfig.toString()
                dumped shouldNotContain dbPass
                dumped shouldNotContain "redis-secret-pass"
                dumped shouldNotContain jwtSecret
                dumped shouldNotContain unleashToken
                dumped shouldNotContain bootstrapSecret
            }
        }
    })
