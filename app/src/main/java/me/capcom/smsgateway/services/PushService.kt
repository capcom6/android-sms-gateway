package me.capcom.smsgateway.services

import android.content.Context
import me.capcom.smsgateway.modules.gateway.workers.RegistrationWorker
import me.capcom.smsgateway.modules.logs.LogsService
import me.capcom.smsgateway.modules.logs.db.LogEntry
import org.koin.core.component.KoinComponent
import org.koin.core.component.get

/**
 * OnePulse Texting: Google Firebase push has been removed.
 *
 * The app talks only to the OnePulse server and receives commands over its
 * direct (SSE) connection, so registration always goes ahead without a push token.
 *
 * Modified by VAOne Agency from SMS Gateway for Android (Apache License 2.0).
 */
object PushService : KoinComponent {
    fun register(context: Context) {
        get<LogsService>().insert(
            priority = LogEntry.Priority.INFO,
            module = "PushService",
            message = "Direct connection only: registering without a push token"
        )
        RegistrationWorker.start(context, null)
    }
}
