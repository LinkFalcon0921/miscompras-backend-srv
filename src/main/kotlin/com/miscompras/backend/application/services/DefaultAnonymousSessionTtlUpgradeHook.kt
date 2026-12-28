package com.miscompras.backend.application.services

import com.miscompras.backend.contracts.auth.AnonymousSessionTtlPolicy
import com.miscompras.backend.contracts.auth.AnonymousSessionTtlUpgradeHook
import com.miscompras.backend.contracts.auth.DeviceBindingStore
import com.miscompras.backend.contracts.common.ClockProvider
import com.miscompras.backend.contracts.config.AnonymousAuthConfig
import com.miscompras.backend.contracts.persistence.TransactionMode
import com.miscompras.backend.contracts.persistence.TransactionRunner
import org.slf4j.LoggerFactory

/**
 * Default [AnonymousSessionTtlUpgradeHook] (`0.8.3`) that promotes an active anonymous session's
 * `expires_at` from `baseTtlHours` (`24h`) up to `created_at + ttlHours` (`72h` hard cap) when
 * the user creates a room or redeems an invite while `auth_anonymous_dynamic_ttl_enabled=true`.
 */
class DefaultAnonymousSessionTtlUpgradeHook(
    private val transactionRunner: TransactionRunner,
    private val deviceBindingStore: DeviceBindingStore,
    private val anonymousAuthConfig: AnonymousAuthConfig,
    private val ttlPolicy: AnonymousSessionTtlPolicy,
    private val clockProvider: ClockProvider,
    private val isDynamicTtlEnabled: () -> Boolean,
) : AnonymousSessionTtlUpgradeHook {
    private val logger = LoggerFactory.getLogger(DefaultAnonymousSessionTtlUpgradeHook::class.java)

    override suspend fun onRoomMembershipEstablished(
        userId: String,
        roomId: String,
    ) {
        if (!isDynamicTtlEnabled()) return
        val now = clockProvider.nowEpochMillis()
        val extended =
            transactionRunner.execute(TransactionMode.ReadWrite) {
                val record = deviceBindingStore.findByUserId(userId) ?: return@execute false
                if (record.revokedAtEpochMs != null || ttlPolicy.isExpired(record.expiresAtEpochMs, now)) {
                    return@execute false
                }
                val upgradedExpiresAt =
                    ttlPolicy.calculateExpiresAtEpochMs(
                        ttlHours = anonymousAuthConfig.ttlHours.toInt(),
                        nowEpochMs = record.createdAtEpochMs,
                    )
                deviceBindingStore.extendExpirationIfGreater(
                    userId = userId,
                    newExpiresAtEpochMs = upgradedExpiresAt,
                    nowEpochMs = now,
                )
            }
        if (extended) {
            logger.debug("Extended anonymous session TTL to {}h cap for room membership [userId={}].", anonymousAuthConfig.ttlHours, userId)
        }
    }
}
