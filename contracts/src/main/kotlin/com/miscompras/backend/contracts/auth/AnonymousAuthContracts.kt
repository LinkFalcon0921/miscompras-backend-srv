package com.miscompras.backend.contracts.auth

import com.miscompras.backend.contracts.common.SafeObjectLogFormatter
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Request payload for creating or resuming an idempotent anonymous device-bound session.
 */
@Serializable
data class AnonymousSessionRequest(
    @SerialName("device_installation_id")
    val deviceInstallationId: String,
) {
    override fun toString(): String =
        SafeObjectLogFormatter.format(
            "AnonymousSessionRequest",
            "deviceInstallationId" to deviceInstallationId,
        )
}

/**
 * Request payload for rotating an anonymous session's refresh token.
 */
@Serializable
data class RefreshTokenRequest(
    @SerialName("refresh_token")
    val refreshToken: String,
) {
    override fun toString(): String =
        SafeObjectLogFormatter.format(
            "RefreshTokenRequest",
            "refreshToken" to refreshToken,
        )
}

/**
 * Response payload returned on anonymous session creation, resumption, or refresh.
 */
@Serializable
data class AuthSessionResponse(
    @SerialName("access_token")
    val accessToken: String,
    @SerialName("refresh_token")
    val refreshToken: String,
    @SerialName("user_id")
    val userId: String,
    @SerialName("account_state")
    val accountState: String = ACCOUNT_STATE_ANONYMOUS,
    @SerialName("expires_at")
    val expiresAt: Long,
) {
    override fun toString(): String =
        SafeObjectLogFormatter.format(
            "AuthSessionResponse",
            "accessToken" to accessToken,
            "refreshToken" to refreshToken,
            "userId" to userId,
            "accountState" to accountState,
            "expiresAt" to expiresAt,
        )

    companion object {
        const val ACCOUNT_STATE_ANONYMOUS: String = "anonymous"
    }
}

/**
 * Response payload returned after revoking an authenticated session via `POST /v1/auth/logout`.
 */
@Serializable
data class AuthLogoutResponse(
    @SerialName("revoked")
    val revoked: Boolean,
)

/**
 * Immutable persistence record representing a device-bound anonymous session stored in the
 * relational database (never in Valkey).
 */
data class AnonymousSessionRecord(
    val id: String,
    val deviceHash: String,
    val userId: String,
    val refreshTokenHash: String,
    val previousRefreshTokenHash: String? = null,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long = createdAtEpochMs,
    val expiresAtEpochMs: Long,
    val revokedAtEpochMs: Long? = null,
) {
    init {
        require(id.isNotBlank()) { "AnonymousSessionRecord.id must not be blank." }
        require(deviceHash.isNotBlank()) { "AnonymousSessionRecord.deviceHash must not be blank." }
        require(userId.isNotBlank()) { "AnonymousSessionRecord.userId must not be blank." }
        require(refreshTokenHash.isNotBlank()) { "AnonymousSessionRecord.refreshTokenHash must not be blank." }
        require(expiresAtEpochMs > createdAtEpochMs) {
            "AnonymousSessionRecord.expiresAtEpochMs must be > createdAtEpochMs."
        }
    }

    fun isActiveAt(nowEpochMs: Long): Boolean = revokedAtEpochMs == null && nowEpochMs < expiresAtEpochMs

    override fun toString(): String =
        SafeObjectLogFormatter.format(
            "AnonymousSessionRecord",
            "id" to id,
            "deviceHash" to deviceHash,
            "userId" to userId,
            "refreshTokenHash" to refreshTokenHash,
            "previousRefreshTokenHash" to previousRefreshTokenHash,
            "createdAtEpochMs" to createdAtEpochMs,
            "updatedAtEpochMs" to updatedAtEpochMs,
            "expiresAtEpochMs" to expiresAtEpochMs,
            "revokedAtEpochMs" to revokedAtEpochMs,
        )
}

/**
 * Segregated persistence port for device-bound anonymous sessions (`device_hash -> user_id`,
 * `refresh_token_hash`, and DB-persisted `expires_at`).
 *
 * All operations are synchronous JDBC calls executed inside a `TransactionRunner` block.
 */
interface DeviceBindingStore {
    fun findActiveByDeviceHash(
        deviceHash: String,
        nowEpochMs: Long,
    ): AnonymousSessionRecord?

    fun findByRefreshTokenHash(refreshTokenHash: String): AnonymousSessionRecord?

    fun findByPreviousRefreshTokenHash(previousRefreshTokenHash: String): AnonymousSessionRecord?

    fun findByUserId(userId: String): AnonymousSessionRecord?

    fun findExpiredSessionUserIds(nowEpochMs: Long): List<String>

    fun create(record: AnonymousSessionRecord): AnonymousSessionRecord

    fun rotateRefreshToken(
        sessionId: String,
        expectedRefreshTokenHash: String,
        newRefreshTokenHash: String,
        nowEpochMs: Long,
    ): AnonymousSessionRecord?

    fun revokeBySessionId(
        sessionId: String,
        revokedAtEpochMs: Long,
    ): Boolean

    fun revokeByUserId(
        userId: String,
        revokedAtEpochMs: Long,
    ): Int

    fun deleteByDeviceHash(deviceHash: String): Int

    fun deleteInactiveByDeviceHash(
        deviceHash: String,
        nowEpochMs: Long,
    ): Int

    fun migrateDeviceHash(
        sessionId: String,
        expectedOldDeviceHash: String,
        newDeviceHash: String,
        nowEpochMs: Long,
    ): Boolean

    fun extendExpirationIfGreater(
        userId: String,
        newExpiresAtEpochMs: Long,
        nowEpochMs: Long,
    ): Boolean

    fun purgeExpiredAndRevoked(
        nowEpochMs: Long,
        revokedBeforeEpochMs: Long,
    ): Int
}

/**
 * Segregated authentication identity port for the `0.8.0` anonymous session lifecycle.
 */
interface AuthIdentityPort {
    suspend fun createOrResumeAnonymous(request: AnonymousSessionRequest): AuthSessionResponse

    suspend fun refreshSession(request: RefreshTokenRequest): AuthSessionResponse

    suspend fun logout(userId: String): AuthLogoutResponse
}

/**
 * Application service contract for anonymous device-bound sessions.
 */
interface AnonymousSessionService : AuthIdentityPort
