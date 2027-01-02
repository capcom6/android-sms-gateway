package me.capcom.smsgateway.modules.messages

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.telephony.SmsMessage
import android.util.Log
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import me.capcom.smsgateway.domain.ProcessingState
import me.capcom.smsgateway.modules.events.EventBus
import me.capcom.smsgateway.modules.logs.LogsService
import me.capcom.smsgateway.modules.logs.LogsSettings
import me.capcom.smsgateway.modules.logs.db.LogEntry
import me.capcom.smsgateway.modules.messages.events.MessageStateChangedEvent
import me.capcom.smsgateway.modules.messages.providers.FakeLogEntriesDao
import me.capcom.smsgateway.modules.messages.providers.FakeKeyValueStorage
import me.capcom.smsgateway.modules.messages.providers.SendMessageProviderFactory
import me.capcom.smsgateway.modules.messages.providers.fakeContext
import me.capcom.smsgateway.modules.messages.providers.fakeMessagesSettings
import me.capcom.smsgateway.modules.messages.providers.fakeSimSelector
import me.capcom.smsgateway.receivers.EventsReceiver
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MessagesServiceDeliveryTest {

    private val messageId = "m1"
    private val phone = "+79990000001"

    private lateinit var dao: FakeMessagesDao
    private lateinit var eventBus: EventBus
    private lateinit var logDao: FakeLogEntriesDao
    private lateinit var service: MessagesService

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>()) } returns 0

        dao = FakeMessagesDao()
        dao.seed(messageId, seedRecipients = listOf(phone to ProcessingState.Sent))
        eventBus = EventBus()
        logDao = FakeLogEntriesDao()
        val logsService = LogsService(logDao, LogsSettings(FakeKeyValueStorage()))
        val machine = MessageStateService(dao, eventBus)
        val settings = fakeMessagesSettings()
        service = MessagesService(
            context = fakeContext(),
            settings = settings,
            dao = dao,
            messages = MessagesRepository(dao, machine),
            machine = machine,
            logsService = logsService,
            sendProviderFactory = SendMessageProviderFactory(emptyList()),
            simSelector = fakeSimSelector(),
            simLimiter = SimLimiter(settings, dao),
        )
    }

    @After
    fun tearDown() {
        unmockkStatic(Log::class)
        unmockkStatic(SmsMessage::class)
    }

    private fun TestScope.collectStateEvents(): MutableList<MessageStateChangedEvent> {
        val collected = mutableListOf<MessageStateChangedEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            eventBus.events.collect { event ->
                if (event is MessageStateChangedEvent) collected += event
            }
        }
        return collected
    }

    private fun deliveredIntent(pdu: ByteArray?): Intent {
        val bundle = mockk<Bundle>()
        every { bundle.getByteArray("pdu") } returns pdu
        every { bundle.getString("uri") } returns null
        val intent = mockk<Intent>()
        every { intent.action } returns EventsReceiver.ACTION_DELIVERED
        every { intent.extras } returns bundle
        every { intent.getStringExtra("format") } returns "3gpp"
        every { intent.dataString } returns "$messageId|$phone"
        return intent
    }

    private fun stubParsedSms(rawStatus: Int) {
        val sms = mockk<SmsMessage>()
        every { sms.status } returns rawStatus
        every { sms.serviceCenterAddress } returns "+79990000000"
        mockkStatic(SmsMessage::class)
        every { SmsMessage.createFromPdu(any<ByteArray>(), any<String>()) } returns sms
        every { SmsMessage.createFromPdu(any<ByteArray>()) } returns sms
    }

    @Test
    fun promotionReplayWithoutPduMarksDelivered() = runTest {
        val events = collectStateEvents()

        service.processStateIntent(deliveredIntent(pdu = null), Activity.RESULT_OK)

        assertEquals(ProcessingState.Delivered, dao.recipientState(messageId, phone))
        assertEquals(1, events.size)
        assertEquals(ProcessingState.Delivered, events.single().state)
        assertTrue(
            logDao.entries.any { it.message == "Delivery confirmed without status-report PDU" }
        )
        assertFalse(
            logDao.entries.any { it.priority == LogEntry.Priority.WARN }
        )
    }

    @Test
    fun malformedPduLeavesStateUnchanged() = runTest {
        collectStateEvents()
        mockkStatic(SmsMessage::class)
        every { SmsMessage.createFromPdu(any<ByteArray>(), any<String>()) } returns null
        every { SmsMessage.createFromPdu(any<ByteArray>()) } returns null

        service.processStateIntent(deliveredIntent(pdu = byteArrayOf(1, 2, 3)), Activity.RESULT_OK)

        assertEquals(ProcessingState.Sent, dao.recipientState(messageId, phone))
        assertTrue(
            logDao.entries.any {
                it.message == "Delivery report has no parsable PDU, leaving recipient state unchanged"
            }
        )
    }

    @Test
    fun parseThrowLeavesStateUnchanged() = runTest {
        collectStateEvents()
        mockkStatic(SmsMessage::class)
        every { SmsMessage.createFromPdu(any<ByteArray>(), any<String>()) } throws RuntimeException("bad pdu")
        every { SmsMessage.createFromPdu(any<ByteArray>()) } throws RuntimeException("bad pdu")

        service.processStateIntent(deliveredIntent(pdu = byteArrayOf(1, 2, 3)), Activity.RESULT_OK)

        assertEquals(ProcessingState.Sent, dao.recipientState(messageId, phone))
        assertTrue(logDao.entries.any { it.message == "Can't parse delivery report" })
    }

    @Test
    fun validPduDeliveredStillParses() = runTest {
        collectStateEvents()
        stubParsedSms(rawStatus = 0)

        service.processStateIntent(deliveredIntent(pdu = byteArrayOf(1, 2, 3)), Activity.RESULT_OK)

        assertEquals(ProcessingState.Delivered, dao.recipientState(messageId, phone))
        assertTrue(logDao.entries.any { it.message == "Delivery report parsed" })
    }

    @Test
    fun validPduFailedStillParses() = runTest {
        collectStateEvents()
        stubParsedSms(rawStatus = 0b1000000)

        service.processStateIntent(deliveredIntent(pdu = byteArrayOf(1, 2, 3)), Activity.RESULT_OK)

        assertEquals(ProcessingState.Failed, dao.recipientState(messageId, phone))
    }

    @Test
    fun canceledDeliveredWithoutPduMarksFailed() = runTest {
        collectStateEvents()

        service.processStateIntent(deliveredIntent(pdu = null), Activity.RESULT_CANCELED)

        assertEquals(ProcessingState.Failed, dao.recipientState(messageId, phone))
    }
}
