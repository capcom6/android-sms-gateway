package me.capcom.smsgateway.modules.webhooks

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal object WebhookQueueCoordinator {
    internal val mutex = Mutex()

    private var generation = 0L
    private var finalized = false
    private var stopped = false

    internal suspend fun begin(): Long = mutex.withLock {
        generation++
        finalized = false
        generation
    }

    internal fun isCurrent(token: Long): Boolean = generation == token

    internal fun finalize(token: Long) {
        if (isCurrent(token)) {
            finalized = true
        }
    }

    internal fun isFinalized(): Boolean = finalized

    /**
     * Mark delivery as stopped/stopped-clear under [mutex] so a dispatcher
     * call that already saved its event but has not scheduled work yet
     * cannot schedule a processor after stop. The mutex serializes stop
     * against that scheduling critical section.
     */
    internal suspend fun stop() {
        mutex.withLock {
            stopped = true
        }
    }

    internal suspend fun start() {
        mutex.withLock {
            stopped = false
        }
    }

    internal fun isStopped(): Boolean = stopped
}
