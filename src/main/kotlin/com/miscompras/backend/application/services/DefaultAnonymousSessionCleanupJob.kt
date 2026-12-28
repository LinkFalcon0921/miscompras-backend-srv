package com.miscompras.backend.application.services

import com.miscompras.backend.contracts.auth.AnonymousSessionCleanupJob
import com.miscompras.backend.contracts.auth.AnonymousSessionExpirationHandler
import com.miscompras.backend.contracts.auth.DeviceBindingStore
import com.miscompras.backend.contracts.common.ClockProvider
import com.miscompras.backend.contracts.config.AnonymousAuthConfig
import com.miscompras.backend.contracts.persistence.TransactionMode
import com.miscompras.backend.contracts.persistence.TransactionRunner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Supervised asynchronous [AnonymousSessionCleanupJob] that periodically purges expired
 * and revoked anonymous sessions from the relational database without blocking shutdown.
 */
class DefaultAnonymousSessionCleanupJob(
    private val transactionRunner: TransactionRunner,
    private val deviceBindingStore: DeviceBindingStore,
    private val anonymousAuthConfig: AnonymousAuthConfig,
    private val clockProvider: ClockProvider,
    private val expirationHandler: AnonymousSessionExpirationHandler? = null,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
) : AnonymousSessionCleanupJob {
    private val logger = LoggerFactory.getLogger(DefaultAnonymousSessionCleanupJob::class.java)
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val started = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)

    @Volatile
    private var loopJob: Job? = null

    override fun start() {
        if (closed.get() || !started.compareAndSet(false, true)) {
            return
        }
        val intervalMs = anonymousAuthConfig.cleanupIntervalMillis
        loopJob =
            scope.launch {
                while (isActive) {
                    delay(intervalMs)
                    try {
                        val purged = runCleanupOnce()
                        if (purged > 0) {
                            logger.info("Purged {} expired/revoked anonymous sessions from database.", purged)
                        }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (ex: Exception) {
                        logger.warn("Anonymous session cleanup iteration failed: {}", ex.message)
                    }
                }
            }
    }

    override suspend fun runCleanupOnce(): Int {
        val now = clockProvider.nowEpochMillis()
        if (expirationHandler != null) {
            val expiredUserIds =
                transactionRunner.execute(TransactionMode.ReadOnlyReplica()) {
                    deviceBindingStore.findExpiredSessionUserIds(nowEpochMs = now)
                }
            expiredUserIds.forEach { userId ->
                expirationHandler.handleExpiredSession(userId = userId, nowEpochMs = now)
            }
        }
        val revokedBefore = (now - anonymousAuthConfig.revokedRetentionMillis).coerceAtLeast(0L)
        return transactionRunner.execute(TransactionMode.ReadWrite) {
            deviceBindingStore.purgeExpiredAndRevoked(
                nowEpochMs = now,
                revokedBeforeEpochMs = revokedBefore,
            )
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) {
            return
        }
        loopJob?.cancel()
        scope.cancel()
    }
}
