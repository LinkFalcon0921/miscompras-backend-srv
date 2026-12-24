package com.miscompras.backend.realtime

import com.miscompras.backend.contracts.health.ComponentHealth
import com.miscompras.backend.contracts.health.HealthStatus
import com.miscompras.backend.contracts.realtime.RoomEventBroadcaster
import com.miscompras.core.contracts.RoomEventEnvelope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/**
 * Safe no-op [RoomEventBroadcaster] activated when `BackendFeatureFlag.SSE_REALTIME_ENABLED`
 * is disabled via `.properties` or environment variables.
 */
class DefaultNoOpRoomEventBroadcaster : RoomEventBroadcaster {
    override val componentName: String = "realtime-noop"

    override suspend fun publish(
        roomId: String,
        envelope: RoomEventEnvelope,
    ) = Unit

    override fun subscribe(roomId: String): Flow<RoomEventEnvelope> = emptyFlow()

    override suspend fun checkHealth(): ComponentHealth = ComponentHealth(componentName, HealthStatus.Healthy, latencyMs = 0L)

    override fun close() = Unit
}
