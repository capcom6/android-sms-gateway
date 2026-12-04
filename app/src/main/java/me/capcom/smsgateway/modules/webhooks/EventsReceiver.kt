package me.capcom.smsgateway.modules.webhooks

import android.util.Log
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import me.capcom.smsgateway.domain.ProcessingState
import me.capcom.smsgateway.helpers.SubscriptionsHelper
import me.capcom.smsgateway.modules.events.EventBus
import me.capcom.smsgateway.modules.events.EventsReceiver
import me.capcom.smsgateway.modules.messages.events.MessageStateChangedEvent
import me.capcom.smsgateway.modules.ping.events.PingEvent
import me.capcom.smsgateway.modules.webhooks.domain.WebHookEvent
import me.capcom.smsgateway.modules.webhooks.payload.SmsEventPayload
import org.koin.core.component.get
import java.util.Date

class EventsReceiver : EventsReceiver() {
    override suspend fun collect(eventBus: EventBus) {
        coroutineScope {
            launch {
                eventBus.collect<PingEvent> {
                    Log.d("EventsReceiver", "Event: $it")

                    get<WebHooksService>().emit(
                        get(),
                        WebHookEvent.SystemPing,
                        mapOf("health" to it.health)
                    )
                }
            }

            launch {
                eventBus.collect<MessageStateChangedEvent> messageState@ { event ->
                    Log.d("EventsReceiver", "Event: $event")

                    val eventsToEmit = eventsForState(event.state)
                    if (eventsToEmit.isEmpty()) {
                        return@messageState
                    }

                    // Get sender's device number using SubscriptionsHelper
                    val context = get<android.content.Context>()
                    val sender = event.simNumber?.let { simIndex ->
                        SubscriptionsHelper.getPhoneNumber(context, simIndex - 1)
                    }

                    event.phoneNumbers.forEach { destination ->
                        val payload = when (eventsToEmit.first()) {
                            WebHookEvent.SmsSent -> SmsEventPayload.SmsSent(
                                messageId = event.id,
                                simNumber = event.simNumber,
                                partsCount = event.partsCount ?: -1,
                                sentAt = Date(),
                                sender = sender,
                                recipient = destination,
                            )

                            WebHookEvent.SmsDelivered -> SmsEventPayload.SmsDelivered(
                                messageId = event.id,
                                simNumber = event.simNumber,
                                deliveredAt = Date(),
                                sender = sender,
                                recipient = destination,
                            )

                            WebHookEvent.SmsFailed -> SmsEventPayload.SmsFailed(
                                messageId = event.id,
                                simNumber = event.simNumber,
                                failedAt = Date(),
                                reason = event.error ?: "Unknown",
                                sender = sender,
                                recipient = destination,
                            )

                            WebHookEvent.SmsCancelled -> SmsEventPayload.SmsCancelled(
                                messageId = event.id,
                                simNumber = event.simNumber,
                                cancelledAt = Date(),
                                sender = sender,
                                recipient = destination,
                            )

                            else -> return@forEach
                        }

                        eventsToEmit.forEach { eventType ->
                            get<WebHooksService>().emit(
                                get(), eventType, payload
                            )
                        }
                    }
                }
            }
        }
    }

    companion object {
        // Dual-emission strategy B: outgoing states emit the legacy sms:* name first
        // and the new message:* name second. Exact event equality means each
        // registration matches only its own family; no alias matching belongs here.
        fun eventsForState(state: ProcessingState): List<WebHookEvent> = when (state) {
            ProcessingState.Sent -> listOf(WebHookEvent.SmsSent, WebHookEvent.MessageSent)
            ProcessingState.Delivered -> listOf(
                WebHookEvent.SmsDelivered,
                WebHookEvent.MessageDelivered,
            )

            ProcessingState.Failed -> listOf(WebHookEvent.SmsFailed, WebHookEvent.MessageFailed)
            ProcessingState.Cancelled -> listOf(
                WebHookEvent.SmsCancelled,
                WebHookEvent.MessageCancelled,
            )

            else -> emptyList()
        }
    }
}
