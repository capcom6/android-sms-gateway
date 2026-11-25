package me.capcom.smsgateway.modules.webhooks

import android.content.Context
import com.google.gson.GsonBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.capcom.smsgateway.extensions.configure
import me.capcom.smsgateway.modules.logs.LogsService
import me.capcom.smsgateway.modules.logs.db.LogEntry
import me.capcom.smsgateway.modules.webhooks.db.WebhookQueueRepository
import me.capcom.smsgateway.modules.webhooks.domain.WebHookEventDTO
import me.capcom.smsgateway.modules.webhooks.workers.WebhookQueueProcessorWorker

class WebhookQueueDispatcher(
    private val queueRepository: WebhookQueueRepository,
    private val logsService: LogsService,
) {
    private val gson = GsonBuilder().configure().create()

    fun enqueue(
        context: Context,
        url: String,
        data: WebHookEventDTO,
        internetRequired: Boolean,
    ) {
        val appContext = context.applicationContext
        val queueId = runBlocking {
            queueRepository.enqueueWebhook(
                url = url,
                payload = gson.toJson(data),
            )
        }

        logsService.insert(
            LogEntry.Priority.DEBUG,
            NAME,
            "Webhook enqueued to persistent queue",
            mapOf(
                "queueId" to queueId,
                "url" to url,
                "internetRequired" to internetRequired
            )
        )

        // Schedule synchronously (off the main thread) before returning: the
        // emit path can run inside a broadcast or content-observer callback
        // that does not keep the process alive, so a fire-and-forget launch
        // here could be reclaimed before WorkManager persisted the request
        // and strand the saved event. The coordinator mutex serializes this
        // against the worker's final queue check and a concurrent stop; the
        // stopped flag makes a stop that lands first win over this call.
        runBlocking {
            withContext(Dispatchers.IO) {
                try {
                    WebhookQueueCoordinator.mutex.withLock {
                        if (!WebhookQueueCoordinator.isStopped()) {
                            WebhookQueueProcessorWorker.start(
                                context = appContext,
                                internetRequired = internetRequired,
                                policy = WebhookQueueProcessorWorker.resolvePolicy(appContext),
                            )
                        }
                    }
                } catch (e: Exception) {
                    logsService.insert(
                        LogEntry.Priority.ERROR,
                        NAME,
                        "Failed to start webhook queue processing: ${e.message}",
                        mapOf(
                            "error" to e.toString(),
                            "url" to url
                        )
                    )
                }
            }
        }
    }

    suspend fun onStopped() {
        WebhookQueueCoordinator.stop()
    }

    suspend fun onStarted() {
        WebhookQueueCoordinator.start()
    }
}
