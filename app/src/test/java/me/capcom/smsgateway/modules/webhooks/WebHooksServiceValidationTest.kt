package me.capcom.smsgateway.modules.webhooks

import android.content.Context
import android.webkit.URLUtil
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import me.capcom.smsgateway.domain.EntitySource
import me.capcom.smsgateway.modules.gateway.GatewaySettings
import me.capcom.smsgateway.modules.localserver.LocalServerSettings
import me.capcom.smsgateway.modules.logs.LogsService
import me.capcom.smsgateway.modules.notifications.NotificationsService
import me.capcom.smsgateway.modules.webhooks.db.WebHook
import me.capcom.smsgateway.modules.webhooks.db.WebHooksDao
import me.capcom.smsgateway.modules.webhooks.domain.WebHookDTO
import me.capcom.smsgateway.modules.webhooks.domain.WebHookEvent
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module

class WebHooksServiceValidationTest {
    private val dao = FakeWebHooksDao()
    private val service = WebHooksService(
        webHooksDao = dao,
        localServerSettings = mockk(relaxed = true),
        gatewaySettings = mockk(relaxed = true),
        webhooksSettings = mockk(relaxed = true),
        notificationsService = mockk(relaxed = true),
        logsService = mockk(relaxed = true),
        queueDispatcher = mockk(relaxed = true),
    )

    @Before
    fun stubPlatformDependencies() {
        val context = mockk<Context>(relaxed = true)
        every { context.getString(any<Int>()) } returns "notification"
        mockkStatic(URLUtil::class)
        every { URLUtil.isHttpsUrl(any()) } returns true
        every { URLUtil.isHttpUrl(any()) } returns false
        startKoin { modules(module { single<Context> { context } }) }
    }

    @After
    fun unstubPlatformDependencies() {
        stopKoin()
        unmockkStatic(URLUtil::class)
    }

    @Test
    fun `replace accepts every new message event name`() {
        listOf(
            WebHookEvent.MessageSent,
            WebHookEvent.MessageDelivered,
            WebHookEvent.MessageFailed,
            WebHookEvent.MessageCancelled,
        ).forEach { event ->
            val result = service.replace(EntitySource.Local, dto(event))

            assertEquals(event, result.event)
            assertEquals(event, dao.stored[result.id]?.event)
        }
    }

    @Test
    fun `replace still accepts every legacy outgoing name`() {
        listOf(
            WebHookEvent.SmsSent,
            WebHookEvent.SmsDelivered,
            WebHookEvent.SmsFailed,
            WebHookEvent.SmsCancelled,
        ).forEach { event ->
            val result = service.replace(EntitySource.Local, dto(event))

            assertEquals(event, result.event)
        }
    }

    @Test
    fun `selectByEvent matches only exact registered event`() {
        service.replace(EntitySource.Local, dto(WebHookEvent.SmsSent, id = "legacy"))
        service.replace(EntitySource.Local, dto(WebHookEvent.MessageSent, id = "new"))

        assertEquals(listOf("legacy"), dao.selectByEvent(WebHookEvent.SmsSent).map { it.id })
        assertEquals(listOf("new"), dao.selectByEvent(WebHookEvent.MessageSent).map { it.id })
    }

    @Test
    fun `registration of every enum value is accepted`() {
        WebHookEvent.values().forEach { event ->
            assertTrue("event $event must be accepted", service.replace(EntitySource.Local, dto(event)).event == event)
        }
    }

    private fun dto(event: WebHookEvent, id: String? = null) = WebHookDTO(
        id = id,
        deviceId = null,
        url = "https://example.com/hook",
        event = event,
        source = EntitySource.Local,
    )

    private class FakeWebHooksDao : WebHooksDao {
        val stored = mutableMapOf<String, WebHook>()

        override fun select(): List<WebHook> = stored.values.toList()

        override fun selectByEvent(event: WebHookEvent): List<WebHook> =
            stored.values.filter { it.event == event }

        override fun selectBySource(source: EntitySource): List<WebHook> =
            stored.values.filter { it.source == source }

        override fun exists(source: EntitySource, id: String): Boolean = stored[id]?.source == source

        override fun upsert(webHook: WebHook) {
            stored[webHook.id] = webHook
        }

        override fun upsertAll(webHooks: List<WebHook>) {
            webHooks.forEach { stored[it.id] = it }
        }

        override fun delete(source: EntitySource, id: String) {
            if (stored[id]?.source == source) stored.remove(id)
        }

        override fun deleteBySource(source: EntitySource) {
            stored.entries.removeAll { it.value.source == source }
        }
    }
}
