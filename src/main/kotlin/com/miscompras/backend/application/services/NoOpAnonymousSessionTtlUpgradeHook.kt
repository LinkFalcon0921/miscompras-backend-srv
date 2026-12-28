package com.miscompras.backend.application.services

import com.miscompras.backend.contracts.auth.AnonymousSessionTtlUpgradeHook

/**
 * Default no-op [AnonymousSessionTtlUpgradeHook] keeping `createRoom` / `redeemInvite` extension
 * points wired for future `24h` vs `72h` feature-flag TTL upgrades without altering `0.8.2` behavior.
 */
class NoOpAnonymousSessionTtlUpgradeHook : AnonymousSessionTtlUpgradeHook {
    override suspend fun onRoomMembershipEstablished(
        userId: String,
        roomId: String,
    ) {
        // Intentionally no-op in 0.8.2.
    }
}
