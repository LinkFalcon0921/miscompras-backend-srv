package com.miscompras.backend.application.services

import com.miscompras.backend.contracts.auth.AnonymousSessionRecord
import com.miscompras.backend.contracts.auth.AnonymousSessionRequest
import com.miscompras.backend.contracts.auth.AnonymousSessionService
import com.miscompras.backend.contracts.auth.AnonymousSessionTtlPolicy
import com.miscompras.backend.contracts.auth.AuthLogoutResponse
import com.miscompras.backend.contracts.auth.AuthSessionResponse
import com.miscompras.backend.contracts.auth.DeviceBindingStore
import com.miscompras.backend.contracts.auth.RefreshTokenRequest
import com.miscompras.backend.contracts.common.AppError
import com.miscompras.backend.contracts.common.BackendDomainException
import com.miscompras.backend.contracts.common.ClockProvider
import com.miscompras.backend.contracts.common.IdGenerator
import com.miscompras.backend.contracts.common.InfrastructureError
import com.miscompras.backend.contracts.config.AnonymousAuthConfig
import com.miscompras.backend.contracts.config.JwtConfig
import com.miscompras.backend.contracts.config.RateLimitConfig
import com.miscompras.backend.contracts.persistence.TransactionMode
import com.miscompras.backend.contracts.persistence.TransactionRunner
import com.miscompras.backend.contracts.security.AuthenticatedPrincipalPayload
import com.miscompras.backend.contracts.security.DistributedRateLimitStore
import com.miscompras.backend.contracts.security.TokenIssuer
import com.miscompras.core.contracts.ApiErrorCode
import org.slf4j.LoggerFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * Default [AnonymousSessionService] managing device-bound anonymous sessions with
 * stateless [AnonymousSessionTtlPolicy], SHA-256 salted device hashing, refresh token
 * rotation, and replay detection (`previous_refresh_token_hash`).
 */
class DefaultAnonymousSessionService(
    private val transactionRunner: TransactionRunner,
    private val deviceBindingStore: DeviceBindingStore,
    private val tokenIssuer: TokenIssuer?,
    private val anonymousAuthConfig: AnonymousAuthConfig,
    private val ttlPolicy: AnonymousSessionTtlPolicy,
    private val clockProvider: ClockProvider,
    private val idGenerator: IdGenerator,
    private val isAnonymousAuthEnabled: () -> Boolean,
    private val jwtExpirationSeconds: Long = JwtConfig.DEFAULT_EXPIRATION_SECONDS,
    private val rateLimitStore: DistributedRateLimitStore? = null,
    private val rateLimitWindowSeconds: Long = RateLimitConfig.DEFAULT_REFILL_PERIOD_SECONDS,
    private val isRateLimitingEnabled: () -> Boolean = { true },
    private val isDynamicTtlEnabled: () -> Boolean = { false },
) : AnonymousSessionService {
    private val logger = LoggerFactory.getLogger(DefaultAnonymousSessionService::class.java)
    private val secureRandom = SecureRandom()

    override suspend fun createOrResumeAnonymous(request: AnonymousSessionRequest): AuthSessionResponse {
        ensureEnabled()
        val issuer = requireTokenIssuer()
        val deviceId = request.deviceInstallationId.trim()
        if (deviceId.isEmpty() || deviceId.length > MAX_DEVICE_ID_LENGTH) {
            throw BackendDomainException(
                AppError.InvalidPayload(
                    message = "device_installation_id must be non-blank and at most $MAX_DEVICE_ID_LENGTH characters.",
                ),
            )
        }

        val now = clockProvider.nowEpochMillis()
        val deviceHash = sha256Hex("${anonymousAuthConfig.deviceHashPepper}:$deviceId")
        val previousDeviceHash =
            anonymousAuthConfig.previousDeviceHashPepper?.let { prevPepper ->
                sha256Hex("$prevPepper:$deviceId")
            }

        enforceDeviceRateLimit(deviceHash)

        val rawRefreshToken = generateOpaqueRefreshToken()
        val refreshTokenHash = sha256Hex(rawRefreshToken)

        val record =
            transactionRunner.execute(TransactionMode.ReadWrite) {
                val existing = resolveOrMigrateActiveSession(deviceHash, previousDeviceHash, now)
                if (existing != null && !ttlPolicy.isExpired(existing.expiresAtEpochMs, now)) {
                    val rotated =
                        deviceBindingStore.rotateRefreshToken(
                            sessionId = existing.id,
                            expectedRefreshTokenHash = existing.refreshTokenHash,
                            newRefreshTokenHash = refreshTokenHash,
                            nowEpochMs = now,
                        )
                    rotated ?: throw BackendDomainException(
                        AppError.Conflict(
                            errorCode = ApiErrorCode.IDEMPOTENCY_CONFLICT,
                            message = "Concurrent anonymous session rotation detected. Please retry.",
                            retryable = true,
                        ),
                    )
                } else {
                    deviceBindingStore.deleteByDeviceHash(deviceHash)
                    if (previousDeviceHash != null) {
                        deviceBindingStore.deleteInactiveByDeviceHash(previousDeviceHash, now)
                    }
                    val initialTtlHours =
                        if (isDynamicTtlEnabled()) {
                            anonymousAuthConfig.baseTtlHours
                        } else {
                            anonymousAuthConfig.ttlHours
                        }
                    val expiresAt =
                        ttlPolicy.calculateExpiresAtEpochMs(
                            ttlHours = initialTtlHours.toInt(),
                            nowEpochMs = now,
                        )
                    val created =
                        AnonymousSessionRecord(
                            id = idGenerator.nextId(),
                            deviceHash = deviceHash,
                            userId = idGenerator.nextId(),
                            refreshTokenHash = refreshTokenHash,
                            previousRefreshTokenHash = null,
                            createdAtEpochMs = now,
                            updatedAtEpochMs = now,
                            expiresAtEpochMs = expiresAt,
                            revokedAtEpochMs = null,
                        )
                    deviceBindingStore.create(created)
                }
            }

        val accessToken =
            issueCappedAnonymousToken(
                issuer = issuer,
                userId = record.userId,
                nowEpochMs = now,
                sessionExpiresAtEpochMs = record.expiresAtEpochMs,
            )
        return AuthSessionResponse(
            accessToken = accessToken,
            refreshToken = rawRefreshToken,
            userId = record.userId,
            accountState = AuthSessionResponse.ACCOUNT_STATE_ANONYMOUS,
            expiresAt = record.expiresAtEpochMs,
        )
    }

    override suspend fun refreshSession(request: RefreshTokenRequest): AuthSessionResponse {
        ensureEnabled()
        val issuer = requireTokenIssuer()
        val rawToken = request.refreshToken.trim()
        if (rawToken.isEmpty()) {
            throw BackendDomainException(
                AppError.Unauthorized(message = "Refresh token is missing or invalid."),
            )
        }

        val now = clockProvider.nowEpochMillis()
        val currentHash = sha256Hex(rawToken)
        val newRawRefreshToken = generateOpaqueRefreshToken()
        val newRefreshTokenHash = sha256Hex(newRawRefreshToken)

        var expiredDetected = false
        val rotated =
            transactionRunner.execute(TransactionMode.ReadWrite) {
                val existing = deviceBindingStore.findByRefreshTokenHash(currentHash)
                if (existing != null) {
                    if (existing.revokedAtEpochMs != null) {
                        null
                    } else if (ttlPolicy.isExpired(existing.expiresAtEpochMs, now)) {
                        expiredDetected = true
                        null
                    } else {
                        deviceBindingStore.rotateRefreshToken(
                            sessionId = existing.id,
                            expectedRefreshTokenHash = currentHash,
                            newRefreshTokenHash = newRefreshTokenHash,
                            nowEpochMs = now,
                        )
                    }
                } else {
                    val replayed = deviceBindingStore.findByPreviousRefreshTokenHash(currentHash)
                    if (replayed != null) {
                        deviceBindingStore.revokeBySessionId(sessionId = replayed.id, revokedAtEpochMs = now)
                        logger.warn(
                            "Security alert: refresh token replay detected [event=refresh_token_replay, sessionId={}, userId={}]. Session revoked.",
                            replayed.id,
                            replayed.userId,
                        )
                    }
                    null
                }
            } ?: if (expiredDetected) {
                throw BackendDomainException(
                    AppError.Unauthorized(
                        message = "Anonymous session has expired.",
                        details = mapOf("reason" to AuthenticatedPrincipalPayload.ERROR_CODE_ANONYMOUS_SESSION_EXPIRED),
                    ),
                )
            } else {
                throw BackendDomainException(
                    AppError.Unauthorized(message = "Refresh token is invalid, expired, or revoked."),
                )
            }

        val accessToken =
            issueCappedAnonymousToken(
                issuer = issuer,
                userId = rotated.userId,
                nowEpochMs = now,
                sessionExpiresAtEpochMs = rotated.expiresAtEpochMs,
            )
        return AuthSessionResponse(
            accessToken = accessToken,
            refreshToken = newRawRefreshToken,
            userId = rotated.userId,
            accountState = AuthSessionResponse.ACCOUNT_STATE_ANONYMOUS,
            expiresAt = rotated.expiresAtEpochMs,
        )
    }

    override suspend fun logout(userId: String): AuthLogoutResponse {
        val now = clockProvider.nowEpochMillis()
        val revokedCount =
            transactionRunner.execute(TransactionMode.ReadWrite) {
                deviceBindingStore.revokeByUserId(userId = userId, revokedAtEpochMs = now)
            }
        return AuthLogoutResponse(revoked = revokedCount > 0)
    }

    private fun ensureEnabled() {
        if (!isAnonymousAuthEnabled()) {
            throw BackendDomainException(
                AppError.Infrastructure(
                    cause =
                        InfrastructureError.Unavailable(
                            component = "anonymous_auth",
                            message = "Anonymous authentication is currently disabled.",
                        ),
                ),
            )
        }
    }

    private fun requireTokenIssuer(): TokenIssuer =
        tokenIssuer ?: throw BackendDomainException(
            AppError.Infrastructure(
                cause =
                    InfrastructureError.Unavailable(
                        component = "anonymous_token_issuer",
                        message = "Anonymous token issuance is unavailable in the active JWT mode.",
                    ),
            ),
        )

    private suspend fun enforceDeviceRateLimit(deviceHash: String) {
        val store = rateLimitStore ?: return
        if (!isRateLimitingEnabled()) return
        val decision =
            store.checkAndIncrement(
                bucket = DEVICE_RATE_LIMIT_BUCKET,
                subject = "device:$deviceHash",
                limit = anonymousAuthConfig.deviceRequestsPerMinute,
                windowSeconds = rateLimitWindowSeconds,
            )
        if (!decision.allowed) {
            throw BackendDomainException(
                AppError.RateLimited(
                    details = mapOf("retryAfterSeconds" to decision.retryAfterSeconds.toString()),
                ),
            )
        }
    }

    private fun resolveOrMigrateActiveSession(
        currentDeviceHash: String,
        previousDeviceHash: String?,
        nowEpochMs: Long,
    ): AnonymousSessionRecord? {
        val current = deviceBindingStore.findActiveByDeviceHash(deviceHash = currentDeviceHash, nowEpochMs = nowEpochMs)
        if (current != null || previousDeviceHash == null) {
            return current
        }
        val legacy =
            deviceBindingStore.findActiveByDeviceHash(deviceHash = previousDeviceHash, nowEpochMs = nowEpochMs)
                ?: return null
        deviceBindingStore.deleteInactiveByDeviceHash(deviceHash = currentDeviceHash, nowEpochMs = nowEpochMs)
        val migrated =
            deviceBindingStore.migrateDeviceHash(
                sessionId = legacy.id,
                expectedOldDeviceHash = previousDeviceHash,
                newDeviceHash = currentDeviceHash,
                nowEpochMs = nowEpochMs,
            )
        return if (migrated) {
            legacy.copy(deviceHash = currentDeviceHash, updatedAtEpochMs = nowEpochMs)
        } else {
            deviceBindingStore.findActiveByDeviceHash(deviceHash = currentDeviceHash, nowEpochMs = nowEpochMs)
        }
    }

    private fun issueCappedAnonymousToken(
        issuer: TokenIssuer,
        userId: String,
        nowEpochMs: Long,
        sessionExpiresAtEpochMs: Long,
    ): String {
        val remainingSeconds = ((sessionExpiresAtEpochMs - nowEpochMs) / MILLIS_PER_SECOND).coerceAtLeast(1L)
        val effectiveTtlSeconds = minOf(jwtExpirationSeconds, remainingSeconds)
        return issuer.generateToken(
            userId = userId,
            expiresInSeconds = effectiveTtlSeconds,
            accountState = AuthSessionResponse.ACCOUNT_STATE_ANONYMOUS,
        )
    }

    private fun generateOpaqueRefreshToken(): String {
        val bytes = ByteArray(REFRESH_TOKEN_BYTES)
        secureRandom.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    private fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString(separator = "") { byte -> "%02x".format(byte) }
    }

    private companion object {
        const val MAX_DEVICE_ID_LENGTH: Int = 256
        const val REFRESH_TOKEN_BYTES: Int = 32
        const val MILLIS_PER_SECOND: Long = 1_000L
        const val DEVICE_RATE_LIMIT_BUCKET: String = "auth-anonymous-device"
    }
}
