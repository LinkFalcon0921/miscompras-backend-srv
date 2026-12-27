package com.miscompras.backend.application.services

import com.miscompras.backend.contracts.auth.AnonymousSessionRecord
import com.miscompras.backend.contracts.auth.AnonymousSessionRequest
import com.miscompras.backend.contracts.auth.AnonymousSessionService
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
import com.miscompras.backend.contracts.persistence.TransactionMode
import com.miscompras.backend.contracts.persistence.TransactionRunner
import com.miscompras.backend.contracts.security.TokenIssuer
import com.miscompras.core.contracts.ApiErrorCode
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * Default [AnonymousSessionService] managing device-bound anonymous sessions with
 * DB-persisted expiration (max 72h / 3 days), SHA-256 salted device hashing, and
 * refresh token rotation.
 */
class DefaultAnonymousSessionService(
    private val transactionRunner: TransactionRunner,
    private val deviceBindingStore: DeviceBindingStore,
    private val tokenIssuer: TokenIssuer?,
    private val anonymousAuthConfig: AnonymousAuthConfig,
    private val clockProvider: ClockProvider,
    private val idGenerator: IdGenerator,
    private val isAnonymousAuthEnabled: () -> Boolean,
) : AnonymousSessionService {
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
        val rawRefreshToken = generateOpaqueRefreshToken()
        val refreshTokenHash = sha256Hex(rawRefreshToken)

        val record =
            transactionRunner.execute(TransactionMode.ReadWrite) {
                val existing = deviceBindingStore.findActiveByDeviceHash(deviceHash = deviceHash, nowEpochMs = now)
                if (existing != null) {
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
                    val expiresAt = now + anonymousAuthConfig.ttlMillis
                    val created =
                        AnonymousSessionRecord(
                            id = idGenerator.nextId(),
                            deviceHash = deviceHash,
                            userId = idGenerator.nextId(),
                            refreshTokenHash = refreshTokenHash,
                            createdAtEpochMs = now,
                            expiresAtEpochMs = expiresAt,
                            revokedAtEpochMs = null,
                        )
                    deviceBindingStore.create(created)
                }
            }

        val accessToken = issuer.generateToken(userId = record.userId)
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

        val rotated =
            transactionRunner.execute(TransactionMode.ReadWrite) {
                val existing =
                    deviceBindingStore.findByRefreshTokenHash(currentHash)
                        ?: throw BackendDomainException(
                            AppError.Unauthorized(message = "Refresh token is invalid, expired, or revoked."),
                        )

                if (!existing.isActiveAt(now)) {
                    throw BackendDomainException(
                        AppError.Unauthorized(message = "Refresh token is invalid, expired, or revoked."),
                    )
                }

                deviceBindingStore.rotateRefreshToken(
                    sessionId = existing.id,
                    expectedRefreshTokenHash = currentHash,
                    newRefreshTokenHash = newRefreshTokenHash,
                    nowEpochMs = now,
                ) ?: throw BackendDomainException(
                    AppError.Unauthorized(message = "Refresh token is invalid, expired, or revoked."),
                )
            }

        val accessToken = issuer.generateToken(userId = rotated.userId)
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
    }
}
