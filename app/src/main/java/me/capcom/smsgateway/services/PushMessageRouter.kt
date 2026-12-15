package me.capcom.smsgateway.services

import android.util.Log
import com.google.firebase.messaging.RemoteMessage
import me.capcom.smsgateway.modules.events.ExternalEvent
import me.capcom.smsgateway.modules.events.ExternalEventType
import me.capcom.smsgateway.modules.gateway.GatewaySettings
import me.capcom.smsgateway.modules.logs.LogsService
import me.capcom.smsgateway.modules.logs.db.LogEntry
import me.capcom.smsgateway.modules.orchestrator.EventsRouter
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

class PushMessageRouter : KoinComponent {
    private val logsService by inject<LogsService>()
    private val eventsRouter by inject<EventsRouter>()
    private val gatewaySettings by inject<GatewaySettings>()

    fun onMessageReceived(message: RemoteMessage) {
        try {
            Log.d(MODULE_NAME, message.data.toString())

            // The server keeps the push token after unregister, so it may still deliver
            // commands for the previous registration. Reject them here, at the entry
            // point, rather than letting each consumer re-check the registration.
            if (gatewaySettings.registrationInfo == null) {
                Log.d(MODULE_NAME, "Push message ignored: device is not registered")
                logsService.insert(
                    priority = LogEntry.Priority.INFO,
                    module = MODULE_NAME,
                    message = "Push message ignored: device is not registered"
                )
                return
            }

            val event = message.data["event"]?.let { ExternalEventType.valueOf(it) }
                ?: ExternalEventType.MessageEnqueued
            val data = message.data["data"]

            Log.d(MODULE_NAME, "Routing event: $event with data: $data")

            eventsRouter.route(
                ExternalEvent(
                    type = event,
                    data = data,
                )
            )
        } catch (e: Throwable) {
            Log.e(MODULE_NAME, "Error processing push message", e)
            logsService.insert(
                priority = LogEntry.Priority.ERROR,
                module = MODULE_NAME,
                message = "Failed to process push message: ${e.message}",
                mapOf("error" to e.toString())
            )
        }
    }

    companion object {
        private const val MODULE_NAME = "PushService"
    }
}
