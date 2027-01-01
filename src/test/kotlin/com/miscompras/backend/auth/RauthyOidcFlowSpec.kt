package com.miscompras.backend.auth

import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import com.miscompras.backend.application.services.DefaultRauthyOidcAuthService
import com.miscompras.backend.config.DefaultEnvConfigLoader
import com.miscompras.backend.config.DefaultHierarchicalConfigSource
import com.miscompras.backend.config.RauthyConfigSectionLoader
import com.miscompras.backend.contracts.auth.OidcAuthClient
import com.miscompras.backend.contracts.auth.OidcExchangeRequest
import com.miscompras.backend.contracts.auth.OidcHandoffPayload
import com.miscompras.backend.contracts.auth.OidcPendingState
import com.miscompras.backend.contracts.auth.OidcRefreshRequest
import com.miscompras.backend.contracts.auth.OidcSessionResponse
import com.miscompras.backend.contracts.auth.OidcStateStore
import com.miscompras.backend.contracts.auth.OidcTokenResponse
import com.miscompras.backend.contracts.auth.PkceProvider
import com.miscompras.backend.contracts.auth.RauthyOidcAuthService
import com.miscompras.backend.contracts.common.ClockProvider
import com.miscompras.backend.contracts.config.AppConfig
import com.miscompras.backend.contracts.config.AppEnvironment
import com.miscompras.backend.contracts.config.ConfigValidationException
import com.miscompras.backend.contracts.config.CorsConfig
import com.miscompras.backend.contracts.config.DatabaseEngineConfig
import com.miscompras.backend.contracts.config.FeatureFlagKeys
import com.miscompras.backend.contracts.config.FeatureFlagRuntimeConfig
import com.miscompras.backend.contracts.config.FlagProviderKind
import com.miscompras.backend.contracts.config.JwtConfig
import com.miscompras.backend.contracts.config.RateLimitConfig
import com.miscompras.backend.contracts.config.RauthyOidcConfig
import com.miscompras.backend.contracts.config.RedisConfig
import com.miscompras.backend.contracts.config.UnleashSdkConfig
import com.miscompras.backend.contracts.security.AuthProviderKind
import com.miscompras.backend.contracts.security.AuthProviderManager
import com.miscompras.backend.contracts.security.AuthenticatedPrincipalPayload
import com.miscompras.backend.contracts.security.TokenVerificationResult
import com.miscompras.backend.flags.MutableUnleashSdkClient
import com.miscompras.backend.flags.unleash.UnleashSdkClient
import com.miscompras.backend.infrastructure.auth.rauthy.DefaultPkceProvider
import com.miscompras.backend.infrastructure.auth.rauthy.DefaultValkeyOidcStateStore
import com.miscompras.backend.infrastructure.redis.DefaultCacheKeyBuilder
import com.miscompras.backend.infrastructure.redis.InMemoryCacheStore
import com.miscompras.backend.module
import com.miscompras.core.models.createCoreJson
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import org.koin.dsl.module
import java.nio.file.Files
import java.time.Instant

class RauthyOidcFlowSpec :
    DescribeSpec({
        val json = createCoreJson()
        val fixedNow = 1_700_000_000_000L
        val clock =
            object : ClockProvider {
                override fun nowEpochMillis(): Long = fixedNow

                override fun nowIsoUtc(): String = "2026-12-28T00:00:00Z"
            }

        describe("RauthyConfigSectionLoader & JWT_JWKS_ALLOW_INSECURE_INTERNAL") {
            val baseStg =
                mapOf(
                    "APP_ENV" to "staging",
                    "PORT" to "8080",
                    "DATABASE_ENGINE" to "postgresql",
                    "DATABASE_URL" to "jdbc:postgresql://postgres:5432/miscompras",
                    "DATABASE_USER" to "mc",
                    "DATABASE_PASSWORD" to "pw",
                    "AUTH_PROVIDER" to "rauthy_jwks",
                    "JWT_MODE" to "jwks",
                    "JWT_ISSUER" to "https://auth.stg.example.com/auth/v1",
                    "JWT_AUDIENCE" to "miscompras-api",
                    "JWT_JWKS_URL" to "http://rauthy:8080/auth/v1/oidc/certs",
                    "CORS_ALLOWED_ORIGINS" to "https://app.stg.example.com",
                    "SERVER_FEATURE_AUTH_RAUTHY_ENABLED" to "true",
                    "RAUTHY_INTERNAL_BASE_URL" to "http://rauthy:8080",
                    "RAUTHY_PUBLIC_BASE_URL" to "https://auth.stg.example.com",
                    "RAUTHY_CLIENT_ID" to "miscompras-api",
                    "RAUTHY_CLIENT_SECRET" to "super-secret-rauthy-client",
                    "RAUTHY_REDIRECT_URI" to "https://api.stg.example.com/v1/auth/rauthy/callback",
                )

            it("rejects http:// internal URLs in staging by default and allows them only with JWT_JWKS_ALLOW_INSECURE_INTERNAL=true") {
                shouldThrow<ConfigValidationException> {
                    DefaultEnvConfigLoader { baseStg[it] }.load()
                }
                shouldThrow<ConfigValidationException> {
                    RauthyConfigSectionLoader.load(
                        DefaultHierarchicalConfigSource(emptyMap(), { baseStg[it] }, { emptyMap() }),
                    )
                }

                val allowed = baseStg + ("JWT_JWKS_ALLOW_INSECURE_INTERNAL" to "true")
                val appCfg = DefaultEnvConfigLoader { allowed[it] }.load()
                appCfg.jwt.jwksAllowInsecureInternal shouldBe true
                appCfg.authProvider shouldBe AuthProviderKind.RAUTHY_JWKS

                val rauthyCfg =
                    RauthyConfigSectionLoader.load(
                        DefaultHierarchicalConfigSource(emptyMap(), { allowed[it] }, { emptyMap() }),
                    )
                rauthyCfg.enabled shouldBe true
                rauthyCfg.toString() shouldNotContain "super-secret-rauthy-client"

                // Also enabled when AUTH_PROVIDER=rauthy_jwks + RAUTHY_* are present without SERVER_FEATURE_AUTH_RAUTHY_ENABLED
                val withoutEnvFlag = allowed - "SERVER_FEATURE_AUTH_RAUTHY_ENABLED"
                val rauthyByProvider =
                    RauthyConfigSectionLoader.load(
                        DefaultHierarchicalConfigSource(emptyMap(), { withoutEnvFlag[it] }, { emptyMap() }),
                    )
                rauthyByProvider.enabled shouldBe true

                // Public base URL and issuer must remain HTTPS even when opt-in is enabled
                val badPublic = allowed + ("RAUTHY_PUBLIC_BASE_URL" to "http://auth.stg.example.com")
                shouldThrow<ConfigValidationException> {
                    RauthyConfigSectionLoader.load(
                        DefaultHierarchicalConfigSource(emptyMap(), { badPublic[it] }, { emptyMap() }),
                    )
                }
                val badIssuer = allowed + ("JWT_ISSUER" to "http://auth.stg.example.com/auth/v1")
                shouldThrow<ConfigValidationException> {
                    DefaultEnvConfigLoader { badIssuer[it] }.load()
                }
            }
        }

        describe("SafeObjectLogFormatter redaction for OIDC models") {
            it("redacts codeVerifier, nonce, handoffCode, clientSecret, and tokens in toString") {
                val pending =
                    OidcPendingState(
                        nonce = "nonce-secret-1",
                        codeVerifier = "verifier-secret-2",
                        redirectUri = "https://api.example.com/cb",
                        createdAtEpochMs = fixedNow,
                    )
                pending.toString() shouldNotContain "nonce-secret-1"
                pending.toString() shouldNotContain "verifier-secret-2"

                val handoff =
                    OidcHandoffPayload(
                        accessToken = "access-jwt-secret",
                        refreshToken = "refresh-secret",
                        expiresIn = 3600L,
                        userId = "u1",
                    )
                handoff.toString() shouldNotContain "access-jwt-secret"
                handoff.toString() shouldNotContain "refresh-secret"

                val req = OidcExchangeRequest(handoffCode = "handoff-secret-xyz")
                req.toString() shouldNotContain "handoff-secret-xyz"
            }
        }

        describe("DefaultPkceProvider and DefaultValkeyOidcStateStore") {
            it("generates S256 challenge and consumes state/handoff strictly once") {
                val pkce: PkceProvider = DefaultPkceProvider()
                val verifier = pkce.generateOpaqueValue(PkceProvider.CODE_VERIFIER_BYTES)
                val challenge = pkce.generateCodeChallengeS256(verifier)
                challenge.isNotBlank() shouldBe true
                challenge shouldBe pkce.generateCodeChallengeS256(verifier)

                val cache = InMemoryCacheStore(clockProvider = clock)
                val keyBuilder = DefaultCacheKeyBuilder(keyPrefix = "mc", environment = AppEnvironment.LOCAL)
                val store = DefaultValkeyOidcStateStore(cacheStore = cache, cacheKeyBuilder = keyBuilder)

                store.saveState(
                    rawState = "raw-state-1",
                    pending =
                        OidcPendingState(
                            nonce = "n1",
                            codeVerifier = verifier,
                            redirectUri = "https://api.example.com/cb",
                            createdAtEpochMs = fixedNow,
                        ),
                    ttlSeconds = 300L,
                )
                store.consumeState("raw-state-1").shouldNotBeNull()
                store.consumeState("raw-state-1").shouldBeNull()
            }
        }

        describe("RauthyAuthRoutes E2E flow (login -> callback handoff_code -> exchange -> refresh -> logout)") {
            it("uses 302 redirect with single-use handoff_code (never tokens in URL) and rejects replays") {
                val tempDb = Files.createTempFile("rauthy-oidc-flow-", ".db").toAbsolutePath().toString()
                val rauthyConfig =
                    RauthyOidcConfig(
                        enabled = true,
                        internalBaseUrl = "http://rauthy:8080",
                        publicBaseUrl = "https://auth.stg.example.com",
                        clientId = "miscompras-api",
                        clientSecret = "client-secret-test",
                        redirectUri = "https://api.stg.example.com/v1/auth/rauthy/callback",
                        allowedReturnUris = listOf("miscompras://auth/callback"),
                        stateTtlSeconds = 300L,
                        handoffTtlSeconds = 60L,
                    )
                val cacheStore = InMemoryCacheStore(clockProvider = clock)
                val keyBuilder = DefaultCacheKeyBuilder(keyPrefix = "mc", environment = AppEnvironment.LOCAL)
                val stateStore: OidcStateStore = DefaultValkeyOidcStateStore(cacheStore, keyBuilder)
                val oidcClient = mockk<OidcAuthClient>(relaxed = true)
                val authManager = mockk<AuthProviderManager>()

                var capturedNonce = ""
                coEvery { oidcClient.exchangeAuthorizationCode(any(), any(), any()) } answers {
                    val idToken =
                        JWT
                            .create()
                            .withSubject("rauthy-user-42")
                            .withClaim("nonce", capturedNonce)
                            .withExpiresAt(Instant.ofEpochMilli(fixedNow + 3_600_000L))
                            .sign(Algorithm.HMAC256("test-id-token-signing-secret-32b!"))
                    OidcTokenResponse(
                        accessToken = "mock-access-token-abc",
                        idToken = idToken,
                        refreshToken = "mock-refresh-token-xyz",
                        expiresIn = 3600L,
                    )
                }
                coEvery { oidcClient.refreshToken("mock-refresh-token-xyz") } returns
                    OidcTokenResponse(
                        accessToken = "mock-access-token-refreshed",
                        refreshToken = "mock-refresh-token-rotated",
                        expiresIn = 3600L,
                    )
                every { authManager.verifyToken(any()) } returns
                    TokenVerificationResult.Valid(
                        AuthenticatedPrincipalPayload(userId = "rauthy-user-42", tokenId = "jti-42"),
                    )

                val oidcService: RauthyOidcAuthService =
                    DefaultRauthyOidcAuthService(
                        config = rauthyConfig,
                        stateStore = stateStore,
                        oidcClient = oidcClient,
                        authProviderManager = authManager,
                        clockProvider = clock,
                        isRauthyOidcEnabled = { true },
                        pkceProvider = DefaultPkceProvider(),
                    )

                val appConfig =
                    AppConfig(
                        environment = AppEnvironment.LOCAL,
                        port = 8080,
                        logLevel = "INFO",
                        database = DatabaseEngineConfig.Turso(primaryUrl = "jdbc:sqlite:$tempDb", maxPoolSize = 1),
                        redis = RedisConfig(enabled = false),
                        jwt =
                            JwtConfig(
                                secret = "rauthy-route-test-jwt-secret-32b!",
                                issuer = "miscompras-test",
                                audience = "miscompras-api",
                            ),
                        cors = CorsConfig(allowedOrigins = listOf("*")),
                        rateLimit = RateLimitConfig(authRequestsPerMinute = 50),
                        featureFlags =
                            mapOf(
                                FeatureFlagKeys.AUTH_RAUTHY_OIDC_ENABLED.propertyKey.lowercase() to true,
                                FeatureFlagKeys.RATE_LIMIT_ENABLED.propertyKey.lowercase() to true,
                            ),
                    )

                testApplication {
                    application {
                        module(
                            appConfig = appConfig,
                            overrideModules =
                                listOf(
                                    module {
                                        single<RauthyOidcConfig> { rauthyConfig }
                                        single<OidcAuthClient> { oidcClient }
                                        single<RauthyOidcAuthService> { oidcService }
                                    },
                                ),
                            initializeInfrastructure = true,
                        )
                    }

                    val noRedirectClient = createClient { followRedirects = false }

                    // 0. Register -> 302 to Rauthy hosted registration (OPEN_USER_REG=true in Rauthy)
                    val regResp = noRedirectClient.get("/v1/auth/rauthy/register")
                    regResp.status shouldBe HttpStatusCode.Found
                    regResp.headers[HttpHeaders.Location] shouldBe "https://auth.stg.example.com/auth/v1/users/register"

                    // 1. Login -> 302 to Rauthy public /authorize with PKCE S256
                    val loginResp = noRedirectClient.get("/v1/auth/rauthy/login?return_to=miscompras://auth/callback")
                    loginResp.status shouldBe HttpStatusCode.Found
                    val authUrl = Url(loginResp.headers[HttpHeaders.Location]!!)
                    loginResp.headers[HttpHeaders.Location].orEmpty() shouldContain "https://auth.stg.example.com/auth/v1/oidc/authorize"
                    val state = authUrl.parameters["state"]!!
                    capturedNonce = authUrl.parameters["nonce"]!!
                    authUrl.parameters["code_challenge_method"] shouldBe "S256"

                    // 2. Callback -> 302 with single-use handoff_code (no tokens in URL)
                    val cbResp = noRedirectClient.get("/v1/auth/rauthy/callback?code=auth-code-123&state=$state")
                    cbResp.status shouldBe HttpStatusCode.Found
                    val location = cbResp.headers[HttpHeaders.Location].orEmpty()
                    location shouldContain "miscompras://auth/callback?code="
                    location shouldNotContain "mock-access-token"
                    location shouldNotContain "mock-refresh-token"
                    val handoffCode = Url(location).parameters["code"]!!

                    // Replaying callback with same state -> 401
                    noRedirectClient.get("/v1/auth/rauthy/callback?code=auth-code-123&state=$state").status shouldBe
                        HttpStatusCode.Unauthorized

                    // 3. Exchange handoff_code -> 200 session tokens
                    val exchangeResp =
                        client.post("/v1/auth/rauthy/exchange") {
                            contentType(ContentType.Application.Json)
                            setBody(json.encodeToString(OidcExchangeRequest.serializer(), OidcExchangeRequest(handoffCode)))
                        }
                    exchangeResp.status shouldBe HttpStatusCode.OK
                    val session = json.decodeFromString(OidcSessionResponse.serializer(), exchangeResp.bodyAsText())
                    session.userId shouldBe "rauthy-user-42"
                    session.accessToken shouldBe "mock-access-token-abc"

                    // Reusing handoff_code -> 401
                    client
                        .post("/v1/auth/rauthy/exchange") {
                            contentType(ContentType.Application.Json)
                            setBody(json.encodeToString(OidcExchangeRequest.serializer(), OidcExchangeRequest(handoffCode)))
                        }.status shouldBe HttpStatusCode.Unauthorized

                    // 4. Refresh & Logout
                    val refreshResp =
                        client.post("/v1/auth/rauthy/refresh") {
                            contentType(ContentType.Application.Json)
                            setBody(json.encodeToString(OidcRefreshRequest.serializer(), OidcRefreshRequest(session.refreshToken!!)))
                        }
                    refreshResp.status shouldBe HttpStatusCode.OK
                    json.decodeFromString(OidcSessionResponse.serializer(), refreshResp.bodyAsText()).accessToken shouldBe
                        "mock-access-token-refreshed"

                    val logoutResp =
                        client.post("/v1/auth/rauthy/logout") {
                            contentType(ContentType.Application.Json)
                            setBody(json.encodeToString(OidcRefreshRequest.serializer(), OidcRefreshRequest("mock-refresh-token-rotated")))
                        }
                    logoutResp.status shouldBe HttpStatusCode.OK
                    coVerify(exactly = 1) { oidcClient.revokeRefreshToken("mock-refresh-token-rotated") }
                }
            }

            it("resolves auth.rauthy.enabled via FlagProviderLink (Unleash) and returns 503 when flag or config.enabled is false") {
                val tempDb = Files.createTempFile("miscompras-rauthy-provider-link", ".db")
                val unleashClient = MutableUnleashSdkClient()
                val rauthyConfig =
                    RauthyOidcConfig(
                        enabled = true,
                        internalBaseUrl = "http://rauthy:8080",
                        publicBaseUrl = "https://auth.stg.example.com",
                        clientId = "miscompras-api",
                        clientSecret = "super-secret-client",
                        redirectUri = "https://api.stg.example.com/v1/auth/rauthy/callback",
                        allowedReturnUris = listOf("miscompras://auth/callback"),
                        allowInsecureInternalJwks = true,
                    )
                val appConfig =
                    AppConfig(
                        environment = AppEnvironment.LOCAL,
                        port = 8080,
                        logLevel = "INFO",
                        database = DatabaseEngineConfig.Turso(primaryUrl = "jdbc:sqlite:$tempDb", maxPoolSize = 1),
                        redis = RedisConfig(enabled = false),
                        jwt =
                            JwtConfig(
                                secret = "rauthy-provider-link-jwt-secret-32b!",
                                issuer = "miscompras-test",
                                audience = "miscompras-api",
                            ),
                        cors = CorsConfig(allowedOrigins = listOf("*")),
                        rateLimit = RateLimitConfig(authRequestsPerMinute = 50),
                        featureFlags = mapOf(FeatureFlagKeys.RATE_LIMIT_ENABLED.propertyKey.lowercase() to true),
                        featureFlagRuntime =
                            FeatureFlagRuntimeConfig(
                                clientProviders = listOf(FlagProviderKind.ENV),
                                serverProviders = listOf(FlagProviderKind.UNLEASH, FlagProviderKind.ENV),
                                unleash =
                                    UnleashSdkConfig(
                                        enabled = true,
                                        apiUrl = "http://unleash:4242/api/",
                                        apiToken = "unleash-rauthy-test-token",
                                    ),
                            ),
                    )

                try {
                    testApplication {
                        application {
                            module(
                                appConfig = appConfig,
                                overrideModules =
                                    listOf(
                                        module {
                                            single<RauthyOidcConfig> { rauthyConfig }
                                            single<UnleashSdkClient> { unleashClient }
                                        },
                                    ),
                                initializeInfrastructure = true,
                            )
                        }

                        val noRedirectClient = createClient { followRedirects = false }

                        // 1. Flag false in Unleash -> 503 ServiceUnavailable
                        unleashClient.setBoolean(FeatureFlagKeys.AUTH_RAUTHY_OIDC_ENABLED.propertyKey, false)
                        noRedirectClient.get("/v1/auth/rauthy/register").status shouldBe HttpStatusCode.ServiceUnavailable

                        // 2. Flag enabled via canonical auth.rauthy.enabled in Unleash -> 302 Found
                        unleashClient.setBoolean(FeatureFlagKeys.AUTH_RAUTHY_OIDC_ENABLED.propertyKey, true)
                        noRedirectClient.get("/v1/auth/rauthy/register").status shouldBe HttpStatusCode.Found
                    }

                    // 3. config.enabled == false even if flag is true -> 503 ServiceUnavailable
                    testApplication {
                        application {
                            module(
                                appConfig = appConfig,
                                overrideModules =
                                    listOf(
                                        module {
                                            single<RauthyOidcConfig> { rauthyConfig.copy(enabled = false) }
                                            single<UnleashSdkClient> { unleashClient }
                                        },
                                    ),
                                initializeInfrastructure = true,
                            )
                        }

                        val noRedirectClient = createClient { followRedirects = false }
                        unleashClient.setBoolean(FeatureFlagKeys.AUTH_RAUTHY_OIDC_ENABLED.propertyKey, true)
                        noRedirectClient.get("/v1/auth/rauthy/register").status shouldBe HttpStatusCode.ServiceUnavailable
                    }
                } finally {
                    Files.deleteIfExists(tempDb)
                }
            }
        }
    })
