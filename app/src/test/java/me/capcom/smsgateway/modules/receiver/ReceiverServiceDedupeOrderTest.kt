package me.capcom.smsgateway.modules.receiver

import android.content.Context
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Job
import me.capcom.smsgateway.modules.gateway.GatewayService
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import me.capcom.smsgateway.modules.incoming.IncomingMessagesService
import me.capcom.smsgateway.modules.incoming.db.IncomingMessage
import me.capcom.smsgateway.modules.logs.LogsService
import me.capcom.smsgateway.modules.receiver.data.InboxMessage
import me.capcom.smsgateway.modules.webhooks.WebHooksService
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import java.util.Date

/**
 * Regression test for Greptile finding on ReceiverService ("Saved history
 * cannot upload"): dedupe must not gate the cloud enqueue. A message already
 * saved locally (e.g. received while cloud upload was disabled) must still
 * be enqueued on re-export; only the local save + webhook are skipped.
 * Cloud re-upload is idempotent server-side ((ext_id, device_id) unique +
 * ON CONFLICT DO NOTHING) and in the pending queue ((type, message_id)
 * unique + IGNORE).
 */
class ReceiverServiceDedupeOrderTest {

    private val logsService: LogsService = mockk(relaxed = true)
    private val incomingService: IncomingMessagesService = mockk(relaxed = true)
    private val gatewayService: GatewayService = mockk(relaxed = true)
    private val webHooksService: WebHooksService = mockk(relaxed = true)
    private val receiverSettings: ReceiverSettings = mockk(relaxed = true)
    private val context: Context = mockk(relaxed = true)

    private lateinit var service: ReceiverService

    @Before
    fun setUp() {
        // No throwing stubs here: mockk answers in stubbing order would make
        // them shadow the per-test save/emit stubs. The duplicate test
        // asserts non-invocation via verify(exactly = 0) instead.
        startKoin {
            modules(
                module {
                    single { logsService }
                    single { incomingService }
                    single { gatewayService }
                    single { webHooksService }
                    single { receiverSettings }
                }
            )
        }
        service = ReceiverService()
    }

    @After
    fun tearDown() {
        stopKoin()
    }

    private fun textMessage() = InboxMessage.Text(
        text = "hello",
        address = "+15550001111",
        date = Date(1_700_000_000_000L),
        subscriptionId = null,
    )

    @Test
    fun `duplicate still enqueues to cloud but skips local save and webhook`() {
        val message = textMessage()
        val uploadJob = mockk<Job>(relaxed = true)
        every { incomingService.isMessageProcessed(message) } returns true
        every {
            gatewayService.enqueueInboxMessage(
                context, message, message.address, null, null, message.date,
            )
        } returns uploadJob

        assertSame(uploadJob, service.process(context, message, triggerWebhooks = true))

        verify(exactly = 1) {
            gatewayService.enqueueInboxMessage(
                context, message, message.address, null, null, message.date,
            )
        }
        verify(exactly = 0) { incomingService.save(any()) }
        verify(exactly = 0) { webHooksService.emit(any(), any(), any()) }
    }

    @Test
    fun `new message enqueues, saves and emits webhook`() {
        val message = textMessage()
        val saved = mockk<IncomingMessage>(relaxed = true)
        every { saved.id } returns message.id
        every { saved.sender } returns message.address
        every { incomingService.isMessageProcessed(message) } returns false
        every { incomingService.save(message) } returns saved

        service.process(context, message, triggerWebhooks = true)

        verify(exactly = 1) {
            gatewayService.enqueueInboxMessage(
                context, message, message.address, null, null, message.date,
            )
        }
        verify(exactly = 1) { incomingService.save(message) }
        verify(exactly = 1) { webHooksService.emit(context, any(), any()) }
    }

    @Test
    fun `process returns null when no upload was launched`() {
        val message = textMessage()
        every { incomingService.isMessageProcessed(message) } returns true
        every {
            gatewayService.enqueueInboxMessage(
                context, message, message.address, null, null, message.date,
            )
        } returns null

        assertNull(service.process(context, message, triggerWebhooks = true))
    }
}
