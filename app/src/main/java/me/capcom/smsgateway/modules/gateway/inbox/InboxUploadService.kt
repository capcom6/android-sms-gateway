package me.capcom.smsgateway.modules.gateway.inbox

import android.content.Context
import android.util.Base64
import com.google.gson.GsonBuilder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.launch
import me.capcom.smsgateway.extensions.configure
import me.capcom.smsgateway.modules.encryption.EncryptionService
import me.capcom.smsgateway.modules.encryption.EncryptionSettings
import me.capcom.smsgateway.modules.gateway.GatewayApi.InboxMessageType
import me.capcom.smsgateway.modules.gateway.MODULE_NAME
import me.capcom.smsgateway.modules.logs.LogsService
import me.capcom.smsgateway.modules.logs.db.LogEntry
import me.capcom.smsgateway.modules.receiver.data.InboxMessage
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import java.util.Date

class InboxUploadService : KoinComponent {
    private val encryptionService: EncryptionService by inject()
    private val encryptionSettings: EncryptionSettings by inject()
    private val repository: InboxUploadRepository by inject()
    private val logsService: LogsService by inject()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val gson = GsonBuilder().configure().create()

    /**
     * Returns the launched job so a cold-process broadcast receiver can keep
     * itself alive with `goAsync()` until the upload row is persisted and
     * WorkManager has scheduled the upload worker; `null` when the upload
     * is skipped synchronously (header-only MMS or no passphrase set).
     */
    fun enqueue(
        context: Context,
        message: InboxMessage,
        sender: String,
        recipient: String?,
        simNumber: Int?,
        date: Date,
    ): Job? {
        // Header-only MMS events have no content and are never uploaded,
        // regardless of the passphrase — skip silently as before.
        if (message is InboxMessage.MmsHeaders) {
            return null
        }

        // The server only accepts encrypted inbox messages, and encryption
        // requires a passphrase. Skip with an actionable message instead of
        // failing inside the encryption provider.
        if (encryptionSettings.passphrase == null) {
            logsService.insert(
                LogEntry.Priority.WARN,
                MODULE_NAME,
                "Inbox upload skipped: encryption passphrase is not set. " +
                        "Set it in Settings → Encryption → Passphrase to upload received messages to the server",
            )
            return null
        }

        return scope.launch {
            try {
                val mapped = mapAndEncrypt(message) ?: return@launch
                repository.enqueue(
                    messageId = mapped.messageId,
                    type = mapped.type,
                    senderEncrypted = encryptionService.encrypt(sender),
                    recipientEncrypted = recipient?.let { encryptionService.encrypt(it) },
                    simNumber = simNumber,
                    messageCreatedAt = date.time,
                    contentEncrypted = mapped.contentEncrypted,
                    attachmentsEncrypted = mapped.attachmentsEncrypted,
                )
                // Await WorkManager's enqueue so the job does not complete
                // (and a goAsync() receiver does not finish) before the work
                // request is persisted — otherwise a cold-started process
                // can be reclaimed with the row saved but nothing scheduled.
                InboxUploadWorker.start(context).result.await()
            } catch (e: Exception) {
                logsService.insert(
                    LogEntry.Priority.ERROR,
                    MODULE_NAME,
                    "Failed to prepare inbox upload",
                    mapOf(
                        "error" to (e.message ?: e.toString()),
                        "stackTrace" to e.stackTraceToString(),
                    )
                )
            }
        }
    }

    private suspend fun mapAndEncrypt(message: InboxMessage): Mapped? {
        return when (message) {
            is InboxMessage.Text -> Mapped(
                messageId = message.id,
                type = InboxMessageType.SMS,
                contentEncrypted = encryptionService.encrypt(message.text),
                attachmentsEncrypted = null,
            )

            is InboxMessage.Data -> Mapped(
                messageId = message.id,
                type = InboxMessageType.DATA_SMS,
                contentEncrypted = encryptionService.encrypt(
                    Base64.encodeToString(message.data ?: ByteArray(0), Base64.NO_WRAP),
                ),
                attachmentsEncrypted = null,
            )

            is InboxMessage.MmsHeaders -> null

            is InboxMessage.MMS -> {
                val omitted = message.attachments.filter { it.data == null }
                if (omitted.isNotEmpty()) {
                    logsService.insert(
                        LogEntry.Priority.WARN,
                        MODULE_NAME,
                        "MMS attachments are too large to be uploaded to the cloud server",
                        mapOf(
                            "messageId" to message.id,
                            "partIds" to omitted.map { it.partId },
                            "sizes" to omitted.map { it.size },
                        ),
                    )
                }

                val attachments = message.attachments.mapNotNull { attachment ->
                    val data = attachment.data ?: return@mapNotNull null
                    EncryptedAttachment(
                        partId = attachment.partId,
                        contentType = attachment.contentType,
                        name = encryptionService.encrypt(attachment.name ?: ""),
                        size = attachment.size,
                        data = encryptionService.encrypt(data),
                    )
                }
                Mapped(
                    messageId = message.id,
                    type = InboxMessageType.MMS_DOWNLOADED,
                    contentEncrypted = encryptionService.encrypt(message.body ?: ""),
                    attachmentsEncrypted = gson.toJson(attachments),
                )
            }
        }
    }

    private data class Mapped(
        val messageId: String,
        val type: String,
        val contentEncrypted: String,
        val attachmentsEncrypted: String?,
    )
}
