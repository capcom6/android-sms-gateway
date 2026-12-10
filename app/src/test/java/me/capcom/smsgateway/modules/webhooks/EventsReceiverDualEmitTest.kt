package me.capcom.smsgateway.modules.webhooks

import android.content.Context
import android.util.Log
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.capcom.smsgateway.domain.EntitySource
import me.capcom.smsgateway.domain.ProcessingState
import me.capcom.smsgateway.modules.events.EventBus
import me.capcom.smsgateway.modules.messages.events.MessageStateChangedEvent
import me.capcom.smsgateway.modules.webhooks.domain.WebHookEvent
import me.capcom.smsgateway.modules.webhooks.payload.MessageEventPayload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module

class EventsReceiverDualEmitTest {
    @Test
    fun `outgoing states emit both legacy and message events`() {
        val expected = mapOf(
            ProcessingState.Sent to listOf(WebHookEvent.SmsSent, WebHookEvent.MessageSent),
            ProcessingState.Delivered to listOf(
                WebHookEvent.SmsDelivered,
                WebHookEvent.MessageDelivered,
            ),
            ProcessingState.Failed to listOf(WebHookEvent.SmsFailed, WebHookEvent.MessageFailed),
            ProcessingState.Cancelled to listOf(
                WebHookEvent.SmsCancelled,
                WebHookEvent.MessageCancelled,
            ),
        )

        assertEquals(4, expected.size)
        expected.forEach { (state, events) ->
            assertEquals(events, EventsReceiver.eventsForState(state))
        }
    }

    @Test
    fun `non outgoing states emit nothing`() {
        assertEquals(emptyList<WebHookEvent>(), EventsReceiver.eventsForState(ProcessingState.Pending))
        assertEquals(emptyList<WebHookEvent>(), EventsReceiver.eventsForState(ProcessingState.Processed))
    }

    @Test
    fun `each outgoing state emits exactly one pair with matching suffix`() {
        listOf(
            ProcessingState.Sent,
            ProcessingState.Delivered,
            ProcessingState.Failed,
            ProcessingState.Cancelled,
        ).forEach { state ->
            val events = EventsReceiver.eventsForState(state)
            assertEquals(2, events.size)
            assertEquals("sms", events[0].value.substringBefore(':'))
            assertEquals("message", events[1].value.substringBefore(':'))
            assertEquals(events[0].value.substringAfter(':'), events[1].value.substringAfter(':'))
        }
    }

    @Test
    fun `message state changed event emits both legacy and message events with shared payload per recipient`() = runBlocking {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0

        val context = mockk<Context>(relaxed = true)
        val webhooks = mockk<WebHooksService>()
        val emissions = java.util.concurrent.CopyOnWriteArrayList<Triple<WebHookEvent, Any, Context>>()
        every { webhooks.emit(any(), any(), any()) } answers {
            emissions.add(Triple(secondArg(), thirdArg(), firstArg()))
            Unit
        }

        val eventBus = EventBus()
        startKoin {
            modules(
                module {
                    single<EventBus> { eventBus }
                    single<Context> { context }
                    single<WebHooksService> { webhooks }
                },
            )
        }

        val receiver = EventsReceiver()
        try {
            receiver.start()

            // let both collectors subscribe before emitting
            delay(200)

            val event = MessageStateChangedEvent(
                id = "msg-1",
                source = EntitySource.Local,
                phoneNumbers = setOf("+10000000001", "+10000000002"),
                state = ProcessingState.Sent,
                simNumber = null,
                partsCount = 1,
                error = null,
            )
            eventBus.emit(event)

            withTimeout(2000) {
                while (emissions.size < 4) delay(10)
            }

            // two recipients * two event names
            assertEquals(4, emissions.size)
            assertEquals(
                listOf(
                    WebHookEvent.SmsSent,
                    WebHookEvent.MessageSent,
                    WebHookEvent.SmsSent,
                    WebHookEvent.MessageSent,
                ),
                emissions.map { it.first },
            )

            // legacy emitted before message; same shared payload instance per recipient
            val firstPayload = emissions[0].second
            assertEquals("+10000000001", (firstPayload as MessageEventPayload).recipient)
            assertSame(firstPayload, emissions[1].second)

            val secondPayload = emissions[2].second
            assertEquals("+10000000002", (secondPayload as MessageEventPayload).recipient)
            assertSame(secondPayload, emissions[3].second)
        } finally {
            receiver.stop()
            stopKoin()
            unmockkStatic(Log::class)
        }
    }
}
