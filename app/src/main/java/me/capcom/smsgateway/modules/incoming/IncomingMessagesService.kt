package me.capcom.smsgateway.modules.incoming

import android.content.Context
import android.net.Uri
import me.capcom.smsgateway.helpers.SubscriptionsHelper
import me.capcom.smsgateway.modules.incoming.db.IncomingMessage
import me.capcom.smsgateway.modules.incoming.db.IncomingMessageType
import me.capcom.smsgateway.modules.incoming.repositories.IncomingMessagesRepository
import me.capcom.smsgateway.modules.incoming.workers.IncomingLogTruncateWorker
import me.capcom.smsgateway.modules.logs.LogsService
import me.capcom.smsgateway.modules.logs.db.LogEntry
import me.capcom.smsgateway.modules.mms.MmsAttachmentStorage
import me.capcom.smsgateway.modules.receiver.data.InboxMessage

class IncomingMessagesService(
    private val context: Context,
    private val settings: IncomingMessagesSettings,
    private val repository: IncomingMessagesRepository,
    private val attachmentStorage: MmsAttachmentStorage,
    private val logsService: LogsService,
) {
    fun save(message: InboxMessage): IncomingMessage {
        val simSlotIndex = message.subscriptionId?.let {
            SubscriptionsHelper.getSimSlotIndex(context, it)
        }
        val simNumber = simSlotIndex?.let { it + 1 }
        val recipient = simSlotIndex?.let {
            SubscriptionsHelper.getPhoneNumber(context, it)
        }

        val type = when (message) {
            is InboxMessage.Text -> IncomingMessageType.SMS
            is InboxMessage.Data -> IncomingMessageType.DATA_SMS
            is InboxMessage.MmsHeaders -> IncomingMessageType.MMS
            is InboxMessage.MMS -> IncomingMessageType.MMS_DOWNLOADED
        }

        return IncomingMessage(
            id = buildId(message),
            type = type,
            sender = message.address,
            recipient = recipient,
            simNumber = simNumber,
            subscriptionId = message.subscriptionId,
            contentPreview = message.toPreview(),
            createdAt = message.date.time,
        ).also {
            try {
                repository.insert(it)
                if (message is InboxMessage.MMS) {
                    persistMmsAttachments(it.id, message)
                }
            } catch (e: Exception) {
                logsService.insert(
                    LogEntry.Priority.ERROR,
                    MODULE_NAME,
                    "Failed to save message",
                    mapOf(
                        "message" to message,
                        "exception" to e.stackTraceToString(),
                    )
                )
            }
        }
    }

    private fun persistMmsAttachments(messageId: String, message: InboxMessage.MMS) {
        message.attachments.forEach { att ->
            when {
                att.omitted || att.data != null ->
                    persistAttachment(messageId, message.messageId, att)

                else -> Unit
            }
        }
    }

    /**
     * Stores an attachment by streaming it from the MMS provider, so its bytes
     * are never held in memory as a whole and stay available on the device
     * beyond the lifetime of the provider entry.
     */
    private fun persistAttachment(
        messageId: String,
        mmsId: String,
        attachment: InboxMessage.MMS.Attachment,
    ) {
        val uri = Uri.parse("content://mms/part/${attachment.partId}")
        try {
            val source = context.contentResolver.openInputStream(uri)
            if (source == null) {
                logsService.insert(
                    LogEntry.Priority.WARN,
                    MODULE_NAME,
                    "MMS attachment is no longer available in the provider",
                    mapOf(
                        "messageId" to messageId,
                        "mmsId" to mmsId,
                        "partId" to attachment.partId,
                    )
                )
                return
            }

            attachmentStorage.storeFromStream(
                messageId,
                attachment.partId,
                attachment.name,
                attachment.contentType,
                source,
            )
        } catch (e: Exception) {
            logsService.insert(
                LogEntry.Priority.WARN,
                MODULE_NAME,
                "Failed to persist MMS attachment",
                mapOf(
                    "messageId" to messageId,
                    "mmsId" to mmsId,
                    "partId" to attachment.partId,
                    "error" to (e.message ?: e.toString()),
                )
            )
        }
    }

    suspend fun count(type: IncomingMessageType?, from: Long, to: Long): Int {
        return repository.count(type, from, to)
    }

    suspend fun select(
        type: IncomingMessageType?,
        from: Long,
        to: Long,
        limit: Int,
        offset: Int
    ): List<IncomingMessage> {
        return repository.select(type, from, to, limit, offset)
    }

    fun getById(id: String): IncomingMessage? {
        return repository.selectById(id)
    }

    fun findAttachment(id: String, partId: Long): MmsAttachmentStorage.StoredAttachment? {
        return attachmentStorage.find(id, partId)
    }

    fun isMessageProcessed(message: InboxMessage): Boolean {
        if (getById(buildId(message)) != null) return true
        // Remove the legacy lookup after 2027-12-05 (one year from 2026-12-05),
        // once rows keyed by the old mms:<hash> format have aged out.
        return message is InboxMessage.MMS && getById(legacyMmsInboxId(message.messageId)) != null
    }

    fun start(context: Context) {
        settings.lifetimeDays ?: return
        IncomingLogTruncateWorker.start(context)
    }

    fun stop(context: Context) {
        IncomingLogTruncateWorker.stop(context)
    }

    suspend fun truncateLog() {
        val lifetime = settings.lifetimeDays ?: return
        repository.truncate(System.currentTimeMillis() - lifetime * 86400000L)
        attachmentStorage.cleanup(lifetime)
    }

    private fun buildId(message: InboxMessage): String {
        val prefix = when (message) {
            is InboxMessage.Data -> "data:"
            is InboxMessage.MMS -> return message.messageId
            is InboxMessage.MmsHeaders -> "mms-header:"
            is InboxMessage.Text -> "text:"
        }

        return prefix + message.hashCode().toString()
    }

    private fun InboxMessage.toPreview(): String {
        return when (this) {
            is InboxMessage.Text -> text
            is InboxMessage.Data -> data?.let { bytes ->
                val preview = bytes.take(64).joinToString(separator = "") { "%02x".format(it) }
                if (bytes.size > 64) "$preview..." else preview
            }
                ?: "Empty data"

            is InboxMessage.MmsHeaders -> subject ?: "MMS notification"
            is InboxMessage.MMS -> body ?: subject ?: "MMS content"
        }
    }
}

internal fun legacyMmsInboxId(messageId: String): String = "mms:" + messageId.hashCode()
