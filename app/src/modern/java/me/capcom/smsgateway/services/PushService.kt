package me.capcom.smsgateway.services

import android.content.Context
import android.util.Log
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import me.capcom.smsgateway.modules.gateway.GatewaySettings
import me.capcom.smsgateway.modules.gateway.PUSH_TOKEN_TYPE_FID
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

    override fun onRegistered(installationId: String) {
        if (gatewaySettings.notificationChannel == GatewaySettings.NotificationChannel.SSE_ONLY) {
            Log.d(this.javaClass.name, "FID registration ignored: SSE_ONLY channel configured")
            RegistrationWorker.start(this@PushService, null)
            return
        }

        Log.d(this.javaClass.name, "FID registration received")
        logsService.insert(
            priority = LogEntry.Priority.INFO,
            module = this.javaClass.simpleName,
            message = "FID registration received",
        )
        RegistrationWorker.start(this@PushService, installationId, PUSH_TOKEN_TYPE_FID)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        messageRouter.onMessageReceived(message)
    }

    companion object : KoinComponent {
        fun register(context: Context): Unit {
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
            FirebaseMessaging.getInstance().register()
                .addOnCompleteListener { task ->
                    if (!task.isSuccessful || task.isCanceled) {
                        logger.insert(
                            priority = LogEntry.Priority.ERROR,
                            module = PushService::class.java.simpleName,
                            message = "FCM registration failed: ${task.exception}"
                        )
                        RegistrationWorker.start(context, null, null)
                        return@addOnCompleteListener
                    }

                    logger.insert(
                        priority = LogEntry.Priority.INFO,
                        module = PushService::class.java.simpleName,
                        message = "FCM registration finished; awaiting onRegistered callback"
                    )
                }
        }
    }
}