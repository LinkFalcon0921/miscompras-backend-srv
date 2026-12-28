package com.miscompras.backend.contracts.auth

import com.miscompras.backend.contracts.cache.CacheStore
import com.miscompras.backend.contracts.config.RauthyOidcConfig
import com.miscompras.backend.contracts.health.ComponentHealth
import com.miscompras.backend.contracts.health.HealthStatus
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import kotlin.time.Duration

class RauthyOidcContractsSpec :
    DescribeSpec({
        describe("RauthyOidcConfig") {
            it("normalizes base URLs, validates bounds, and redacts clientSecret in toString") {
                val cfg =
                    RauthyOidcConfig(
                        enabled = true,
                        internalBaseUrl = "http://rauthy:8080/",
                        publicBaseUrl = "https://auth.example.com/",
                        clientId = "miscompras-api",
                        clientSecret = "super-secret-oidc-client",
                        redirectUri = "https://api.example.com/v1/auth/rauthy/callback",
                        allowedReturnUris = listOf("miscompras://auth/callback"),
                        stateTtlSeconds = 300L,
                        handoffTtlSeconds = 60L,
                        allowInsecureInternalJwks = true,
                    )
                cfg.normalizedInternalBaseUrl shouldBe "http://rauthy:8080"
                cfg.normalizedPublicBaseUrl shouldBe "https://auth.example.com"
                cfg.toString() shouldNotContain "super-secret-oidc-client"

                shouldThrow<IllegalArgumentException> { RauthyOidcConfig(stateTtlSeconds = 10L) }
                shouldThrow<IllegalArgumentException> { RauthyOidcConfig(stateTtlSeconds = 1000L) }
                shouldThrow<IllegalArgumentException> { RauthyOidcConfig(handoffTtlSeconds = 5L) }
                shouldThrow<IllegalArgumentException> { RauthyOidcConfig(handoffTtlSeconds = 200L) }
                shouldThrow<IllegalArgumentException> { RauthyOidcConfig(httpConnectTimeoutMs = 0L) }
                shouldThrow<IllegalArgumentException> { RauthyOidcConfig(httpRequestTimeoutMs = 0L) }
                shouldThrow<IllegalArgumentException> { RauthyOidcConfig(enabled = true) }
            }
        }

        describe("OIDC DTOs and safe toString redaction") {
            it("redacts secrets, verifiers, nonces, handoff codes, and tokens across all DTOs") {
                val pending =
                    OidcPendingState(
                        nonce = "nonce-val",
                        codeVerifier = "verifier-val",
                        redirectUri = "https://api.example.com/cb",
                        returnTo = "miscompras://auth/callback",
                        createdAtEpochMs = 1_000L,
                    )
                pending.toString() shouldNotContain "nonce-val"
                pending.toString() shouldNotContain "verifier-val"

                val handoff =
                    OidcHandoffPayload(
                        accessToken = "acc-val",
                        refreshToken = "ref-val",
                        expiresIn = 3600L,
                        userId = "u-1",
                    )
                handoff.toString() shouldNotContain "acc-val"
                handoff.toString() shouldNotContain "ref-val"

                val tok =
                    OidcTokenResponse(
                        accessToken = "acc-tok",
                        idToken = "id-tok",
                        refreshToken = "ref-tok",
                    )
                tok.toString() shouldNotContain "acc-tok"
                tok.toString() shouldNotContain "id-tok"
                tok.toString() shouldNotContain "ref-tok"

                val exReq = OidcExchangeRequest(handoffCode = "handoff-val")
                exReq.toString() shouldNotContain "handoff-val"

                val refReq = OidcRefreshRequest(refreshToken = "ref-req-val")
                refReq.toString() shouldNotContain "ref-req-val"

                val sessResp =
                    OidcSessionResponse(
                        accessToken = "sess-acc",
                        refreshToken = "sess-ref",
                        expiresIn = 3600L,
                        userId = "u-1",
                    )
                sessResp.toString() shouldNotContain "sess-acc"
                sessResp.toString() shouldNotContain "sess-ref"
                OidcCallbackRedirect("miscompras://auth/callback?code=c1").redirectUrl shouldBe "miscompras://auth/callback?code=c1"
            }
        }

        describe("CacheStore default getAndDelete") {
            it("gets and deletes an existing key and returns null when absent") {
                val map = mutableMapOf<String, String>()
                val store =
                    object : CacheStore {
                        override val componentName: String = "test"

                        override suspend fun get(key: String): String? = map[key]

                        override suspend fun set(
                            key: String,
                            value: String,
                            ttl: Duration,
                        ) {
                            map[key] = value
                        }

                        override suspend fun delete(key: String): Boolean = map.remove(key) != null

                        override suspend fun ping(): Boolean = true

                        override suspend fun checkHealth(): ComponentHealth = ComponentHealth("test", HealthStatus.Healthy)

                        override fun close() = Unit
                    }
                store.getAndDelete("missing") shouldBe null
                map["k1"] = "v1"
                store.getAndDelete("k1") shouldBe "v1"
                store.getAndDelete("k1") shouldBe null
            }
        }
    })
