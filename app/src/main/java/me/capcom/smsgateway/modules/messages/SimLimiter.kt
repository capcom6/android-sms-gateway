package me.capcom.smsgateway.modules.messages

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import me.capcom.smsgateway.data.dao.MessagesDao
import java.util.concurrent.ConcurrentHashMap

/**
 * Applies the send interval and the limit to each SIM separately
 * ([MessagesSettings.LimitScope.Sim]). SIMs are identified by the 1-based
 * `simNumber`, `0` stands for the unknown one.
 *
 * Cooldowns are kept in memory: they survive a worker REPLACE, but not a
 * process restart. They are changed only under the send mutex.
 */
class SimLimiter(
    private val settings: MessagesSettings,
    private val dao: MessagesDao,
) {
    /** Clock, replaced in tests. */
    internal var now: () -> Long = System::currentTimeMillis

    private data class Limits(
        val sendInterval: IntRange?,
        val period: MessagesSettings.Period,
        val value: Int,
    ) {
        val enabled get() = value > 0 && period != MessagesSettings.Period.Disabled
    }

    /**
     * @property period includes the start, to release the SIM when the clock is moved back
     * @property limits settings the cooldown was made with, it is void when they change
     */
    private class Cooldown(val period: LongRange, val limits: Limits)

    private val cooldowns = ConcurrentHashMap<Int, Cooldown>()

    private val limits
        get() = Limits(settings.sendIntervalRange, settings.limitPeriod, settings.limitValue)

    private val wakeUps = MutableStateFlow(0L)

    /**
     * Read it before looking for a message and pass to [awaitReady], so that
     * a message enqueued in between is not missed.
     */
    val lastWakeUp: Long
        get() = wakeUps.value

    fun wakeUp() = wakeUps.update { it + 1 }

    fun busySims(): Set<Int> {
        val timestamp = now()
        val limits = limits
        return cooldowns.filterValues { timestamp in it.period && it.limits == limits }.keys
    }

    /**
     * @return `true` if the SIM can send now. When the limit is reached, the
     * SIM is held until the deadline without counting messages again
     */
    fun tryAcquire(simNumber: Int, defaultSimNumber: Int): Boolean {
        if (simNumber in busySims()) {
            return false
        }
        // the same values must be used for the whole check, settings may change meanwhile
        val limits = limits
        if (!limits.enabled) {
            return true
        }

        val timestamp = now()
        val period = limits.period.duration
        val processedStats =
            dao.countProcessedFromSim(timestamp - period, simNumber, defaultSimNumber)
        if (processedStats.count < limits.value) {
            return true
        }

        cooldowns[simNumber] =
            Cooldown(timestamp until processedStats.lastTimestamp + period + 1000L, limits)
        return false
    }

    fun onSent(simNumber: Int) {
        val limits = limits
        limits.sendInterval?.let {
            val timestamp = now()
            cooldowns[simNumber] =
                Cooldown(timestamp until timestamp + it.random() * 1000L, limits)
        }
    }

    /**
     * Waits until the first of [busySims] is ready or a message is enqueued,
     * but not longer than a minute, to notice due scheduled messages.
     */
    suspend fun awaitReady(busySims: Set<Int>, lastWakeUp: Long) {
        val timestamp = now()
        val limits = limits
        val readyAt = busySims.minOfOrNull { simNumber ->
            cooldowns[simNumber]?.takeIf { timestamp in it.period && it.limits == limits }
                ?.let { it.period.last + 1 }
                ?: timestamp
        } ?: return

        withTimeoutOrNull(minOf(readyAt - timestamp, MAX_WAIT)) {
            wakeUps.first { it != lastWakeUp }
        }
    }

    companion object {
        private const val MAX_WAIT = 60_000L
    }
}
