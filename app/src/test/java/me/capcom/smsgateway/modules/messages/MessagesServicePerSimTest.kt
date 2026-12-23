package me.capcom.smsgateway.modules.messages

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import me.capcom.smsgateway.data.entities.Message
import me.capcom.smsgateway.data.entities.MessageWithRecipients
import me.capcom.smsgateway.domain.MessageContent
import me.capcom.smsgateway.domain.ProcessingState
import me.capcom.smsgateway.modules.messages.data.StoredSendRequest
import me.capcom.smsgateway.modules.messages.providers.FakeKeyValueStorage
import me.capcom.smsgateway.modules.messages.providers.SendMessageProvider
import me.capcom.smsgateway.modules.messages.providers.SendMessageProviderFactory
import me.capcom.smsgateway.modules.messages.providers.SimSelector
import me.capcom.smsgateway.modules.messages.providers.fakeContext
import me.capcom.smsgateway.modules.messages.providers.fakeLogsService
import me.capcom.smsgateway.modules.messages.providers.fakeMachine
import me.capcom.smsgateway.modules.messages.providers.fakeRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.Date

/**
 * Runs the real send loop in virtual time: [Harness.sent] holds the message ids
 * with the virtual second they were sent at.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class MessagesServicePerSimTest {

    private class PerSimDao(private val now: () -> Long) : FakeMessagesDao() {
        var pendingReads = 0
        var afterPendingRead: () -> Unit = {}
        var afterCount: () -> Unit = {}
        val assigned = mutableListOf<Pair<String, Int>>()

        override suspend fun _setMessageProcessed(id: String) {
            super._setMessageProcessed(id)
            messages[id] = messages.getValue(id).copy(processedAt = now())
        }

        override fun assignSim(id: String, simNumber: Int) {
            assigned += id to simNumber
            super.assignSim(id, simNumber)
        }

        override fun countProcessedFromSim(timestamp: Long, simNumber: Int, defaultSim: Int) =
            super.countProcessedFromSim(timestamp, simNumber, defaultSim).also { afterCount() }

        override fun getPendingFifo(now: Date, busySims: Set<Int>, defaultSim: Int): MessageWithRecipients? {
            pendingReads++
            return super.getPendingFifo(now, busySims, defaultSim).also { afterPendingRead() }
        }

        override fun countExpeditedDue(minPriority: Byte, now: Date): Int =
            messages.values.count { it.state == ProcessingState.Pending && it.priority >= minPriority }
    }

    private class Harness(scope: TestScope, settings: Map<String, *>, slots: Set<Int>?, var defaultSlot: Int?) {
        var clockShift = 0L
        val now = { START + scope.testScheduler.currentTime + clockShift }
        val dao = PerSimDao(now)
        val sent = mutableListOf<Pair<String, Long>>()
        val requestedSims = mutableListOf<Int?>()
        var beforeSend: suspend () -> Unit = {}
        var onSend: (StoredSendRequest) -> Unit = {}

        val settings = MessagesSettings(FakeKeyValueStorage()).apply {
            import(mapOf("processing_order" to "FIFO", "limit_scope" to "Sim") + settings)
        }
        private val machine = fakeMachine(dao)
        private val simSelector =
            SimSelector(fakeContext(), this.settings, { defaultSlot }) { slots }
        val limiter = SimLimiter(this.settings, dao).also { it.now = now }

        private val provider = object : SendMessageProvider {
            override fun supports(content: MessageContent) = true

            override suspend fun send(request: StoredSendRequest) {
                simSelector.select(request.id, request.params)
                beforeSend()
                sent += request.message.id to scope.testScheduler.currentTime / 1000
                requestedSims += request.params.simNumber
                machine.transitionRecipients(request.message.id, ProcessingState.Processed)
                onSend(request)
            }
        }

        val service = MessagesService(
            context = fakeContext(),
            settings = this.settings,
            dao = dao,
            messages = fakeRepository(dao, machine),
            machine = machine,
            logsService = fakeLogsService(),
            sendProviderFactory = SendMessageProviderFactory(listOf(provider)),
            simSelector = simSelector,
            simLimiter = limiter,
        )

        val order get() = sent.map { it.first }
    }

    private fun TestScope.harness(
        vararg settings: Pair<String, *>,
        slots: Set<Int>? = setOf(0, 1),
        defaultSlot: Int? = null,
    ) = Harness(this, mapOf(*settings), slots, defaultSlot)

    private val limitOnePerMinute = arrayOf("limit_period" to "PerMinute", "limit_value" to 1)
    private val intervalTenSeconds = arrayOf("send_interval_min" to 10, "send_interval_max" to 10)

    @Test
    fun deviceScopeKeepsQueueOrderAndWaitsForEveryMessage() = runTest {
        val h = harness(*intervalTenSeconds, "limit_scope" to "Device")
        h.dao.seed("a", simNumber = 1)
        h.dao.seed("b", simNumber = 1)
        h.dao.seed("c", simNumber = 2)

        h.service.sendPendingMessages()

        assertEquals(listOf("a" to 0L, "b" to 10L, "c" to 20L), h.sent)
    }

    @Test
    fun reachedLimitDoesNotBlockAnotherSim() = runTest {
        val h = harness(*limitOnePerMinute)
        h.dao.seed("a", simNumber = 1)
        h.dao.seed("b", simNumber = 1)
        h.dao.seed("c", simNumber = 2)

        h.service.sendPendingMessages()

        assertEquals(listOf("a" to 0L, "c" to 0L, "b" to 61L), h.sent)
    }

    @Test
    fun intervalDoesNotBlockAnotherSim() = runTest {
        val h = harness(*intervalTenSeconds)
        h.dao.seed("a", simNumber = 1)
        h.dao.seed("b", simNumber = 1)
        h.dao.seed("c", simNumber = 2)
        h.dao.seed("d", simNumber = 2)

        h.service.sendPendingMessages()

        assertEquals(listOf("a" to 0L, "c" to 0L, "b" to 10L, "d" to 10L), h.sent)
    }

    @Test
    fun lifoOrderIsKeptWithinSim() = runTest {
        val h = harness(*intervalTenSeconds, "processing_order" to "LIFO")
        h.dao.seed("a", simNumber = 1, createdAt = 1)
        h.dao.seed("b", simNumber = 1, createdAt = 2)
        h.dao.seed("c", simNumber = 2, createdAt = 3)

        h.service.sendPendingMessages()

        assertEquals(listOf("c", "b", "a"), h.order)
    }

    @Test
    fun reachedLimitIsHeldUntilDeadlineOnEarlyWakeUp() = runTest {
        val h = harness("limit_period" to "PerMinute", "limit_value" to 2)
        // "old" leaves the window in 10 s, but the limit is held for a minute after "recent"
        h.dao.seed("old", ProcessingState.Sent, simNumber = 1, processedAt = START - 50_000)
        h.dao.seed("recent", ProcessingState.Sent, simNumber = 1, processedAt = START - 5_000)
        h.dao.seed("a", simNumber = 1)

        val worker = launch { h.service.sendPendingMessages() }
        advanceTimeBy(20_000)
        h.limiter.wakeUp()
        runCurrent()
        assertEquals(emptyList<String>(), h.order)

        worker.join()
        assertEquals(listOf("a" to 56L), h.sent)
    }

    @Test
    fun reachedLimitIsReleasedWhenDisabled() = runTest {
        val h = harness("limit_period" to "PerDay", "limit_value" to 1)
        h.dao.seed("a", simNumber = 1)
        h.dao.seed("b", simNumber = 1)

        val worker = launch { h.service.sendPendingMessages() }
        advanceTimeBy(5_000)
        h.settings.import(mapOf("limit_period" to "Disabled"))
        worker.join()

        assertEquals(listOf("a" to 0L, "b" to 60L), h.sent)
    }

    @Test
    fun workerFinishesWhenTheLastHeldMessageIsCancelled() = runTest {
        val h = harness("limit_period" to "PerDay", "limit_value" to 1)
        h.dao.seed("a", simNumber = 1)
        h.dao.seed("b", simNumber = 1)

        val worker = launch { h.service.sendPendingMessages() }
        advanceTimeBy(5_000)
        h.service.cancelMessage("b")
        worker.join()

        assertEquals(listOf("a"), h.order)
        assertTrue(testScheduler.currentTime <= 61_000)
    }

    @Test
    fun waitsForTheEarliestOfBusySims() = runTest {
        val h = harness("limit_period" to "PerHour", "limit_value" to 2, *intervalTenSeconds)
        h.dao.seed("old1", ProcessingState.Sent, simNumber = 1, processedAt = START)
        h.dao.seed("old2", ProcessingState.Sent, simNumber = 1, processedAt = START)
        h.dao.seed("a", simNumber = 1)
        h.dao.seed("b", simNumber = 2)
        h.dao.seed("c", simNumber = 2)

        h.service.sendPendingMessages()

        assertEquals(listOf("b" to 0L, "c" to 10L, "a" to 3601L), h.sent)
    }

    @Test
    fun limitChangedDuringTheCheckIsNotHeldWithOldPeriod() = runTest {
        val h = harness("limit_period" to "PerDay", "limit_value" to 1)
        h.dao.seed("old", ProcessingState.Sent, simNumber = 1, processedAt = START - 3_600_000)
        h.dao.seed("a", simNumber = 1)
        h.dao.afterCount = {
            h.dao.afterCount = {}
            h.settings.import(mapOf("limit_period" to "PerMinute"))
        }

        h.service.sendPendingMessages()

        assertEquals(listOf("a" to 0L), h.sent)
    }

    @Test
    fun clockMovedBackReleasesSim() = runTest {
        val h = harness(*intervalTenSeconds)
        h.dao.seed("a", simNumber = 1)
        h.dao.seed("b", simNumber = 1)

        val worker = launch { h.service.sendPendingMessages() }
        advanceTimeBy(5_000)
        h.clockShift = -3_600_000L
        worker.join()

        assertEquals(listOf("a" to 0L, "b" to 10L), h.sent)
    }

    @Test
    fun enqueuedMessageForFreeSimInterruptsWaiting() = runTest {
        val h = harness(*intervalTenSeconds)
        h.dao.seed("a", simNumber = 1)
        h.dao.seed("b", simNumber = 1)

        val worker = launch { h.service.sendPendingMessages() }
        advanceTimeBy(3_500)
        h.dao.seed("c", simNumber = 2)
        h.limiter.wakeUp()
        worker.join()

        assertEquals(listOf("a" to 0L, "c" to 3L, "b" to 10L), h.sent)
    }

    @Test
    fun messageEnqueuedRightAfterEmptyCheckIsSent() = runTest {
        val h = harness()
        h.dao.afterPendingRead = {
            // all queries of the only pass have found nothing
            if (h.dao.pendingReads == 2) {
                h.dao.seed("a", simNumber = 1)
                h.limiter.wakeUp()
            }
        }

        h.service.sendPendingMessages()

        assertEquals(listOf("a"), h.order)
    }

    @Test
    fun overlappingWorkersDoNotExceedLimitOfTheSim() = runTest {
        val h = harness(*limitOnePerMinute)
        h.dao.seed("a", simNumber = 1, createdAt = 2)
        h.beforeSend = {
            h.beforeSend = {}
            // the replacing worker selects another message of the same SIM and waits for this send
            h.dao.seed("b", simNumber = 1, createdAt = 1)
            launch { h.service.sendPendingMessages() }
            delay(1_000)
        }

        h.service.sendPendingMessages()
        testScheduler.advanceUntilIdle()

        assertEquals(listOf("a" to 1L, "b" to 62L), h.sent)
    }

    @Test
    fun osDefaultSimChangedWhileAnotherWorkerSendsIsLimited() = runTest {
        val h = harness(*limitOnePerMinute, defaultSlot = 0)
        h.dao.seed("explicit", simNumber = 2, createdAt = 2)
        h.beforeSend = {
            h.beforeSend = {}
            // the replacing worker selects the message for SIM 1 and waits for this send
            h.dao.seed("default", createdAt = 1)
            launch { h.service.sendPendingMessages() }
            delay(1_000)
            h.defaultSlot = 1
        }

        val worker = launch { h.service.sendPendingMessages() }
        worker.join()
        testScheduler.advanceUntilIdle()

        assertEquals(listOf("explicit" to 1L, "default" to 62L), h.sent)
    }

    @Test
    fun intervalSurvivesWorkerRestart() = runTest {
        val h = harness(*intervalTenSeconds)
        h.dao.seed("a", simNumber = 1)
        h.dao.seed("b", simNumber = 1)

        val worker = launch { h.service.sendPendingMessages() }
        advanceTimeBy(4_000)
        worker.cancel()
        h.service.sendPendingMessages()

        assertEquals(listOf("a" to 0L, "b" to 10L), h.sent)
    }

    @Test
    fun roundRobinSimIsAssignedOnceAndLimitedPerSim() = runTest {
        val h = harness(*intervalTenSeconds, "sim_selection_mode" to "RoundRobin", defaultSlot = 0)
        listOf("a", "b", "c", "d").forEach { h.dao.seed(it) }

        h.service.sendPendingMessages()

        // row ids start with 1, so the first message goes to the second slot
        assertEquals(listOf("a" to 2, "b" to 1, "c" to 2, "d" to 1), h.dao.assigned)
        assertEquals(listOf("a" to 0L, "b" to 0L, "c" to 10L, "d" to 10L), h.sent)
    }

    @Test
    fun osDefaultMessagesShareLimitsWithTheirSim() = runTest {
        val h = harness(*limitOnePerMinute, defaultSlot = 1)
        h.dao.seed("default")
        h.dao.seed("explicit", simNumber = 2)
        h.dao.seed("other", simNumber = 1)

        h.service.sendPendingMessages()

        assertEquals(listOf("default" to 0L, "other" to 0L, "explicit" to 61L), h.sent)
        // the OS still picks the SIM
        assertEquals(null, h.requestedSims.first())
    }

    @Test
    fun changedOsDefaultSimDoesNotMoveSentMessages() = runTest {
        val h = harness(*limitOnePerMinute, defaultSlot = 0)
        h.dao.seed("default")
        h.service.sendPendingMessages()

        h.defaultSlot = 1
        h.dao.seed("first", simNumber = 1)
        h.dao.seed("second", simNumber = 2)
        h.service.sendPendingMessages()

        assertEquals(listOf("default" to 0L, "second" to 0L, "first" to 61L), h.sent)
    }

    @Test
    fun unknownOsDefaultSimIsLimitedSeparately() = runTest {
        val h = harness(*limitOnePerMinute, defaultSlot = null)
        h.dao.seed("a")
        h.dao.seed("b")
        h.dao.seed("c", simNumber = 1)

        h.service.sendPendingMessages()

        assertEquals(listOf("a" to 0L, "c" to 0L, "b" to 61L), h.sent)
    }

    @Test
    fun expeditedMessageBypassesLimitsOfItsSimOnce() = runTest {
        val h = harness(*intervalTenSeconds, *limitOnePerMinute)
        h.dao.seed("a", simNumber = 1)
        h.dao.seed("b", simNumber = 1)

        val worker = launch { h.service.sendPendingMessages() }
        advanceTimeBy(2_000)
        h.dao.seed("x", simNumber = 1, priority = Message.PRIORITY_EXPEDITED)
        h.dao.seed("y", simNumber = 1, priority = Message.PRIORITY_EXPEDITED)
        h.limiter.wakeUp()
        worker.join()

        // "x" is sent at once, "y" and "b" obey the limit
        assertEquals(listOf("a", "x", "y", "b"), h.order)
        assertEquals(2L, h.sent[1].second)
        assertTrue(h.sent[2].second >= 60L)
        assertTrue(h.sent[3].second >= h.sent[2].second + 60L)
    }

    @Test
    fun higherExpeditedPriorityBypassesLimitsAfterLowerOne() = runTest {
        val h = harness("limit_period" to "PerDay", "limit_value" to 1)
        h.dao.seed("x", simNumber = 1, priority = 100)
        h.dao.seed("y", simNumber = 1, priority = 100)

        val worker = launch { h.service.sendPendingMessages() }
        advanceTimeBy(5_500)
        h.dao.seed("z", simNumber = 1, priority = 127)
        h.limiter.wakeUp()
        runCurrent()
        advanceTimeBy(1_000)

        assertEquals(listOf("x" to 0L, "z" to 5L), h.sent)
        worker.cancel()
    }

    @Test
    fun sendOnAnotherSimDoesNotUnlockExpeditedMessage() = runTest {
        val h = harness(*intervalTenSeconds)
        h.dao.seed("x", simNumber = 1, priority = Message.PRIORITY_EXPEDITED)
        h.dao.seed("y", simNumber = 1, priority = Message.PRIORITY_EXPEDITED)
        h.dao.seed("z", simNumber = 1, priority = Message.PRIORITY_EXPEDITED)
        h.dao.seed("c", simNumber = 2)

        h.service.sendPendingMessages()

        // no interval after the first expedited message, as in the device scope
        assertEquals(listOf("x" to 0L, "y" to 0L, "c" to 0L, "z" to 10L), h.sent)
    }

    @Test
    fun outsideWorkHoursWaitsForBusyExpeditedMessageWithoutSpinning() = runTest {
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val h = harness(
            *intervalTenSeconds,
            "work_hours_enabled" to true,
            "work_hours_start" to "%02d:00".format((hour + 3) % 24),
            "work_hours_end" to "%02d:00".format((hour + 4) % 24),
        )
        h.dao.seed("x", simNumber = 1, priority = Message.PRIORITY_EXPEDITED)
        h.dao.seed("y", simNumber = 1, priority = Message.PRIORITY_EXPEDITED)
        h.dao.seed("z", simNumber = 1, priority = Message.PRIORITY_EXPEDITED)
        h.dao.seed("c", simNumber = 2)

        val worker = launch { h.service.sendPendingMessages() }
        advanceTimeBy(9_000)

        assertEquals(listOf("x", "y"), h.order)
        assertTrue("reads: ${h.dao.pendingReads}", h.dao.pendingReads < 15)
        worker.cancel()
    }

    @Test
    fun messageExpiredWhileSimIsBusyFailsWithoutUsingTheSim() = runTest {
        val h = harness(*intervalTenSeconds)
        h.dao.seed("a", simNumber = 1)
        h.dao.seed("b", simNumber = 1)
        h.dao.seed("c", simNumber = 1)
        h.onSend = {
            h.dao.messages["b"] = h.dao.messages.getValue("b").copy(validUntil = Date(0))
        }

        h.service.sendPendingMessages()

        assertEquals(listOf("a" to 0L, "c" to 10L), h.sent)
        assertEquals(ProcessingState.Failed, h.dao.storedState("b"))
    }

    @Test
    fun missingSimsFailTheMessageAndKeepTheLoopRunning() = runTest {
        val h = harness(*intervalTenSeconds, slots = emptySet())
        h.dao.seed("a")
        h.dao.seed("b", simNumber = 1)

        h.service.sendPendingMessages()

        assertEquals(ProcessingState.Failed, h.dao.storedState("a"))
        assertEquals(listOf("b"), h.order)
    }

    @Test
    fun limitScopeSettingIsValidatedAndResetByNull() {
        val settings = MessagesSettings(FakeKeyValueStorage())
        assertEquals("Device", settings.export()["limit_scope"])

        assertTrue(settings.import(mapOf("limit_scope" to "Sim")))
        assertEquals("Sim", settings.export()["limit_scope"])
        assertFalse(settings.import(mapOf("limit_scope" to "Sim")))

        val error = runCatching { settings.import(mapOf("limit_scope" to "Slot")) }.exceptionOrNull()
        assertTrue("unexpected: $error", error is IllegalArgumentException)

        settings.import(mapOf("limit_scope" to null))
        assertEquals("Device", settings.export()["limit_scope"])
    }

    companion object {
        private const val START = 1_800_000_000_000L
    }
}
