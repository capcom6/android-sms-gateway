package me.capcom.smsgateway.services

import android.content.Context
import android.util.Log
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import me.capcom.smsgateway.modules.gateway.GatewaySettings
import me.capcom.smsgateway.modules.gateway.workers.RegistrationWorker
import me.capcom.smsgateway.modules.logs.LogsService
import me.capcom.smsgateway.modules.logs.db.LogEntry
import org.koin.core.component.KoinComponent
import org.koin.core.component.get
import org.koin.core.component.inject

class PushService : FirebaseMessagingService(), KoinComponent {
    private val logsService by inject<LogsService>()
    private val gatewaySettings by inject<GatewaySettings>()
    private val messageRouter by lazy { PushMessageRouter() }

    override fun onNewToken(token: String) {
        if (gatewaySettings.notificationChannel == GatewaySettings.NotificationChannel.SSE_ONLY) {
            Log.d(this.javaClass.name, "FCM token ignored: SSE_ONLY channel configured")
            RegistrationWorker.start(this@PushService, null)
            return
        }

        Log.d(this.javaClass.name, "FCM token received")
        logsService.insert(
            priority = LogEntry.Priority.INFO,
            module = this.javaClass.simpleName,
            message = "FCM token received",
        )
        RegistrationWorker.start(this@PushService, token)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        messageRouter.onMessageReceived(message)
    }

    companion object : KoinComponent {
        fun register(context: Context) {
            val logger = get<LogsService>()
            val settings = get<GatewaySettings>()

            if (settings.notificationChannel == GatewaySettings.NotificationChannel.SSE_ONLY) {
                logger.insert(
                    priority = LogEntry.Priority.INFO,
                    module = PushService::class.java.simpleName,
                    message = "FCM registration skipped: SSE_ONLY channel configured"
                )
                RegistrationWorker.start(context, null)
                return
            }

            logger.insert(
                priority = LogEntry.Priority.INFO,
                module = PushService::class.java.simpleName,
                message = "FCM registration started"
            )
            FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
                if (!task.isSuccessful || task.isCanceled) {
                    logger.insert(
                        priority = LogEntry.Priority.ERROR,
                        module = PushService::class.java.simpleName,
                        message = "Fetching FCM registration token failed: ${task.exception}"
                    )
                    RegistrationWorker.start(context, null)
                    return@addOnCompleteListener
                }

                val token = try {
                    task.result
                } catch (e: Throwable) {
                    logger.insert(
                        priority = LogEntry.Priority.ERROR,
                        module = PushService::class.java.simpleName,
                        message = "FCM registration token unavailable: ${e.message}"
                    )
                    null
                }

                logger.insert(
                    priority = LogEntry.Priority.INFO,
                    module = PushService::class.java.simpleName,
                    message = "FCM registration finished",
                    mapOf("token" to token)
                )
                RegistrationWorker.start(context, token)
            }
        }
    }
}
