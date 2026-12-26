package me.capcom.smsgateway.modules.webhooks.domain

import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

class WebHookEventTest {
    private val gson = Gson()

    @Test
    fun `new message events serialize to message wire names`() {
        assertEquals("\"message:sent\"", gson.toJson(WebHookEvent.MessageSent))
        assertEquals("\"message:delivered\"", gson.toJson(WebHookEvent.MessageDelivered))
        assertEquals("\"message:failed\"", gson.toJson(WebHookEvent.MessageFailed))
        assertEquals("\"message:cancelled\"", gson.toJson(WebHookEvent.MessageCancelled))
    }

    @Test
    fun `new message events deserialize from message wire names`() {
        assertEquals(
            WebHookEvent.MessageSent,
            gson.fromJson("\"message:sent\"", WebHookEvent::class.java),
        )
        assertEquals(
            WebHookEvent.MessageDelivered,
            gson.fromJson("\"message:delivered\"", WebHookEvent::class.java),
        )
        assertEquals(
            WebHookEvent.MessageFailed,
            gson.fromJson("\"message:failed\"", WebHookEvent::class.java),
        )
        assertEquals(
            WebHookEvent.MessageCancelled,
            gson.fromJson("\"message:cancelled\"", WebHookEvent::class.java),
        )
    }

    @Test
    fun `all wire names stay stable and unique`() {
        val expected = mapOf(
            "sms:received" to WebHookEvent.SmsReceived,
            "sms:batch:received" to WebHookEvent.SmsBatchReceived,
            "sms:sent" to WebHookEvent.SmsSent,
            "message:device-sent" to WebHookEvent.MessageDeviceSent,
            "sms:delivered" to WebHookEvent.SmsDelivered,
            "sms:failed" to WebHookEvent.SmsFailed,
            "system:ping" to WebHookEvent.SystemPing,
            "sms:data-received" to WebHookEvent.SmsDataReceived,
            "sms:batch:data-received" to WebHookEvent.SmsBatchDataReceived,
            "mms:received" to WebHookEvent.MmsReceived,
            "mms:batch:received" to WebHookEvent.MmsBatchReceived,
            "mms:downloaded" to WebHookEvent.MmsDownloaded,
            "mms:batch:downloaded" to WebHookEvent.MmsBatchDownloaded,
            "app:started" to WebHookEvent.AppStarted,
            "sms:cancelled" to WebHookEvent.SmsCancelled,
            "message:sent" to WebHookEvent.MessageSent,
            "message:delivered" to WebHookEvent.MessageDelivered,
            "message:failed" to WebHookEvent.MessageFailed,
            "message:cancelled" to WebHookEvent.MessageCancelled,
        )

        assertEquals(expected.size, WebHookEvent.values().size)
        assertEquals(expected.size, expected.values.toSet().size)
        expected.forEach { (wire, event) ->
            assertEquals(wire, event.value)
            assertEquals(event, gson.fromJson("\"$wire\"", WebHookEvent::class.java))
        }
    }

    @Test
    fun `batch event mapping is unchanged for incoming events`() {
        assertEquals(WebHookEvent.SmsBatchReceived, WebHookEvent.SmsReceived.batchEvent())
        assertEquals(WebHookEvent.SmsBatchDataReceived, WebHookEvent.SmsDataReceived.batchEvent())
        assertEquals(WebHookEvent.MmsBatchReceived, WebHookEvent.MmsReceived.batchEvent())
        assertEquals(WebHookEvent.MmsBatchDownloaded, WebHookEvent.MmsDownloaded.batchEvent())
    }

    @Test
    fun `message events have no batch variant`() {
        listOf(
            WebHookEvent.MessageSent,
            WebHookEvent.MessageDelivered,
            WebHookEvent.MessageFailed,
            WebHookEvent.MessageCancelled,
        ).forEach { event ->
            try {
                event.batchEvent()
                fail("Expected NotImplementedError for $event")
            } catch (_: NotImplementedError) {
                // new outgoing names intentionally have no batch payload
            }
        }
    }
}
