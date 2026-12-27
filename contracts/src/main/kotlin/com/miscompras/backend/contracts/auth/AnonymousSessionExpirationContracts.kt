package com.miscompras.backend.contracts.auth

/**
 * Coordinates collaborative room cleanup and lock release when an anonymous session expires (`0.8.2`).
 *
 * - Always releases active `card_edit_lock` leases for the expired user.
 * - Leaves rooms with other active members intact (`ACTIVE`).
 * - Transitions solo-creator rooms (`activeMembers <= 1`) idempotently to `RoomState.ARCHIVED`.
 */
interface AnonymousSessionExpirationHandler {
    suspend fun handleExpiredSession(
        userId: String,
        nowEpochMs: Long,
    )
}

/**
 * Extension hook invoked when a user creates a room or redeems an invite, enabling future
 * feature-flag differentiation between `24h` (no room) and `72h` (in room) anonymous TTLs.
 */
interface AnonymousSessionTtlUpgradeHook {
    suspend fun onRoomMembershipEstablished(
        userId: String,
        roomId: String,
    )
}
