package com.miscompras.backend.contracts.auth

import com.miscompras.backend.contracts.config.AnonymousAuthConfig
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain

class AnonymousAuthContractsSpec :
    DescribeSpec({
        describe("AnonymousAuthConfig") {
            it("enforces 1..72 hour TTL bounds and redacts pepper in toString") {
                val cfg = AnonymousAuthConfig(ttlHours = 72L, deviceHashPepper = "super-secret-pepper-value")
                cfg.ttlMillis shouldBe 72L * 3_600_000L
                cfg.toString() shouldNotContain "super-secret-pepper-value"

                shouldThrow<IllegalArgumentException> { AnonymousAuthConfig(ttlHours = 0L) }
                shouldThrow<IllegalArgumentException> { AnonymousAuthConfig(ttlHours = 73L) }
                shouldThrow<IllegalArgumentException> { AnonymousAuthConfig(deviceHashPepper = "   ") }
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
                        createdAtEpochMs = 1_000L,
                        expiresAtEpochMs = 5_000L,
                    )
                record.isActiveAt(4_999L) shouldBe true
                record.isActiveAt(5_000L) shouldBe false
                record.copy(revokedAtEpochMs = 2_000L).isActiveAt(3_000L) shouldBe false
                record.toString() shouldNotContain "hashed-device-abc"
                record.toString() shouldNotContain "hashed-refresh-def"
            }
        }
    })
