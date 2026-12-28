package com.miscompras.backend.contracts.auth

import com.miscompras.backend.contracts.config.AnonymousAuthConfig
import com.miscompras.backend.contracts.security.AuthProviderKind
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain

class AnonymousAuthContractsSpec :
    DescribeSpec({
        describe("AnonymousAuthConfig") {
            it("enforces 1..72 hour TTL bounds, base TTL, pepper rotation, device RPM, and redacts peppers in toString") {
                val cfg =
                    AnonymousAuthConfig(
                        ttlHours = 72L,
                        baseTtlHours = 24L,
                        deviceHashPepper = "super-secret-pepper-value",
                        previousDeviceHashPepper = "older-secret-pepper-value",
                        cleanupIntervalSeconds = 1800L,
                        revokedRetentionSeconds = 3600L,
                        deviceRequestsPerMinute = 5,
                    )
                cfg.ttlMillis shouldBe 72L * 3_600_000L
                cfg.cleanupIntervalMillis shouldBe 1_800_000L
                cfg.revokedRetentionMillis shouldBe 3_600_000L
                cfg.toString() shouldNotContain "super-secret-pepper-value"
                cfg.toString() shouldNotContain "older-secret-pepper-value"

                shouldThrow<IllegalArgumentException> { AnonymousAuthConfig(ttlHours = 0L) }
                shouldThrow<IllegalArgumentException> { AnonymousAuthConfig(ttlHours = 73L) }
                shouldThrow<IllegalArgumentException> { AnonymousAuthConfig(ttlHours = 24L, baseTtlHours = 25L) }
                shouldThrow<IllegalArgumentException> { AnonymousAuthConfig(deviceHashPepper = "   ") }
                shouldThrow<IllegalArgumentException> {
                    AnonymousAuthConfig(deviceHashPepper = "same", previousDeviceHashPepper = "same")
                }
                shouldThrow<IllegalArgumentException> { AnonymousAuthConfig(cleanupIntervalSeconds = 0L) }
                shouldThrow<IllegalArgumentException> { AnonymousAuthConfig(revokedRetentionSeconds = -1L) }
                shouldThrow<IllegalArgumentException> { AnonymousAuthConfig(deviceRequestsPerMinute = 0) }
            }
        }

        describe("AuthProviderKind") {
            it("parses supported aliases and rejects unknown provider names") {
                AuthProviderKind.fromString("local_hmac") shouldBe AuthProviderKind.LOCAL_HMAC
                AuthProviderKind.fromString("hmac") shouldBe AuthProviderKind.LOCAL_HMAC
                AuthProviderKind.fromString("rauthy_jwks") shouldBe AuthProviderKind.RAUTHY_JWKS
                AuthProviderKind.fromString("jwks") shouldBe AuthProviderKind.RAUTHY_JWKS
                AuthProviderKind.fromString("supabase") shouldBe AuthProviderKind.SUPABASE
                shouldThrow<IllegalArgumentException> { AuthProviderKind.fromString("okta") }
            }
        }

        describe("AnonymousAuth DTOs and Record") {
            it("redacts device_installation_id, tokens, and hashes in toString") {
                val req = AnonymousSessionRequest(deviceInstallationId = "device-install-plain-12345")
                req.toString() shouldNotContain "device-install-plain-12345"

                val refreshReq = RefreshTokenRequest(refreshToken = "raw-refresh-token-xyz")
                refreshReq.toString() shouldNotContain "raw-refresh-token-xyz"

                val resp =
                    AuthSessionResponse(
                        accessToken = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJ1MSJ9.sig",
                        refreshToken = "raw-refresh-token-abc",
                        userId = "user-123",
                        expiresAt = 9_000_000L,
                    )
                resp.accountState shouldBe AuthSessionResponse.ACCOUNT_STATE_ANONYMOUS
                resp.toString() shouldNotContain "eyJhbGciOiJIUzI1NiJ9"
                resp.toString() shouldNotContain "raw-refresh-token-abc"

                val record =
                    AnonymousSessionRecord(
                        id = "sess-1",
                        deviceHash = "hashed-device-abc",
                        userId = "user-123",
                        refreshTokenHash = "hashed-refresh-def",
                        previousRefreshTokenHash = "hashed-prev-refresh-ghi",
                        createdAtEpochMs = 1_000L,
                        updatedAtEpochMs = 2_000L,
                        expiresAtEpochMs = 5_000L,
                    )
                record.isActiveAt(4_999L) shouldBe true
                record.isActiveAt(5_000L) shouldBe false
                record.copy(revokedAtEpochMs = 2_000L).isActiveAt(3_000L) shouldBe false
                record.toString() shouldNotContain "hashed-device-abc"
                record.toString() shouldNotContain "hashed-refresh-def"
                record.toString() shouldNotContain "hashed-prev-refresh-ghi"
            }
        }
    })
