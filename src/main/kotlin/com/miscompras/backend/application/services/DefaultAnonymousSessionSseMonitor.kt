package com.miscompras.backend.application.services

import com.miscompras.backend.contracts.auth.AnonymousSessionTtlPolicy
import com.miscompras.backend.contracts.common.ClockProvider
import com.miscompras.backend.contracts.realtime.SessionExpiringSoonSsePayload
import com.miscompras.backend.contracts.realtime.SseStreamFrame
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Asynchronous SSE monitor for anonymous sessions (`0.8.2`).
 *
 * - Emits `session_expiring_soon` at most once per active SSE connection when
 *   `now >= warningThresholdEpochMs` (including immediately on reconnect inside the final hour).
 * - Triggers [onExpired] once `expiresAtEpochMs` is reached so the SSE stream closes cleanly
 *   and releases `card_edit_lock` leases.
 * - Zero `runBlocking`, strict `CancellationException` propagation.
 */
class DefaultAnonymousSessionSseMonitor(
    private val ttlPolicy: AnonymousSessionTtlPolicy,
    private val clockProvider: ClockProvider,
    private val warningLeadHours: Int = DEFAULT_WARNING_LEAD_HOURS,
    private val delayFn: suspend (Long) -> Unit = ::delay,
) {
    suspend fun monitor(
        expiresAtEpochMs: Long,
        emitFrame: suspend (SseStreamFrame) -> Unit,
        onExpired: () -> Unit,
    ) {
        val warningEmitted = AtomicBoolean(false)
        try {
            val warningAt =
                ttlPolicy.warningThresholdEpochMs(
                    expiresAtEpochMs = expiresAtEpochMs,
                    leadHours = warningLeadHours,
                )

            val now = clockProvider.nowEpochMillis()
            if (ttlPolicy.isExpired(expiresAtEpochMs, now)) {
                onExpired()
                return
            }

            if (now >= warningAt) {
                emitWarningOnce(warningEmitted, expiresAtEpochMs, now, emitFrame)
            } else {
                val waitForWarningMs = (warningAt - now).coerceAtLeast(0L)
                if (waitForWarningMs > 0L) {
                    delayFn(waitForWarningMs)
                }
                val afterWarningWait = clockProvider.nowEpochMillis()
                if (ttlPolicy.isExpired(expiresAtEpochMs, afterWarningWait)) {
                    onExpired()
                    return
                }
                emitWarningOnce(warningEmitted, expiresAtEpochMs, afterWarningWait, emitFrame)
            }

            val beforeExpiryNow = clockProvider.nowEpochMillis()
            val waitForExpiryMs = (expiresAtEpochMs - beforeExpiryNow).coerceAtLeast(0L)
            if (waitForExpiryMs > 0L) {
                delayFn(waitForExpiryMs)
            }
            onExpired()
        } catch (ce: CancellationException) {
            throw ce
        }
    }

    private suspend fun emitWarningOnce(
        warningEmitted: AtomicBoolean,
        expiresAtEpochMs: Long,
        nowEpochMs: Long,
        emitFrame: suspend (SseStreamFrame) -> Unit,
    ) {
        if (!warningEmitted.compareAndSet(false, true)) return
        val remainingSeconds = ((expiresAtEpochMs - nowEpochMs) / MILLIS_PER_SECOND).coerceAtLeast(0L)
        emitFrame(
            SseStreamFrame.SessionExpiringSoon(
                SessionExpiringSoonSsePayload(
                    expiresAt = expiresAtEpochMs,
                    remainingSeconds = remainingSeconds,
                ),
            ),
        )
    }

    companion object {
        const val DEFAULT_WARNING_LEAD_HOURS: Int = 1
        private const val MILLIS_PER_SECOND: Long = 1_000L
    }
}
