package me.capcom.smsgateway.modules.webhooks

import me.capcom.smsgateway.domain.ProcessingState
import me.capcom.smsgateway.modules.webhooks.domain.WebHookEvent
import org.junit.Assert.assertEquals
import org.junit.Test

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
}
