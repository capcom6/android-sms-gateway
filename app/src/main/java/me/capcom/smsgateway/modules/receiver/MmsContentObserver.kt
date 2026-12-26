package me.capcom.smsgateway.modules.receiver

import android.net.Uri
import me.capcom.smsgateway.modules.logs.db.LogEntry
import me.capcom.smsgateway.modules.receiver.data.InboxMessage
import org.koin.core.component.inject

class MmsContentObserver : BaseContentObserver(MMS_URI, "MMS inbox") {
    private val storage: StateStorage by inject()
    private val receiverSvc: ReceiverService by inject()
    private val receiverSettings: ReceiverSettings by inject()

    override fun initializeHighWaterMark() {
        if (storage.mmsLastProcessedID == 0L) {
            storage.mmsLastProcessedID = queryMax(MMS_URI, "_id") ?: 0
        }
    }

    override fun processNewMessages() {
        val mark = storage.mmsLastProcessedID
        // msg_type 132 = retrieve-conf (fully downloaded), msg_box 1 = inbox
        val cursor = query(
            MMS_URI,
            arrayOf("_id"),
            "_id > ? AND m_type = 132 AND msg_box = 1",
            arrayOf(mark.toString()),
            "_id ASC"
        ) ?: return

        cursor.use { c ->
            while (c.moveToNext()) {
                val mmsId = c.getLong(0)
                try {
                    processMmsDownloaded(mmsId)
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    break
                } catch (e: Throwable) {
                    logsService.insert(
                        LogEntry.Priority.ERROR,
                        MODULE_NAME,
                        "Failed processing downloaded MMS (id=$mmsId)",
                        mapOf(
                            "mmsId" to mmsId,
                            "error" to (e.message ?: e.toString()),
                            "stackTrace" to e.stackTraceToString(),
                        ),
                    )
                } finally {
                    // Always advance the mark, even when the row failed, so a single
                    // broken MMS can not be reprocessed on every start
                    storage.mmsLastProcessedID = mmsId
                }
            }
        }
    }

    private fun processMmsDownloaded(mmsId: Long) {
        // The content observer fires when the parent MMS row is inserted, but the
        // child addr/part sub-tables may not be populated yet by the telephony
        // framework. Retry a few times with a short delay to wait for them.
        var message: MmsContentReader.MmsMessage? = null
        for (attempt in 1..MMS_DOWNLOAD_MAX_RETRIES) {
            message = MmsContentReader.read(
                context,
                mmsId,
                receiverSettings.mmsMaxInlineAttachmentBytes,
            ) ?: return
            val needsRetry = message.sender == "unknown" || (message.body.isNullOrBlank() && message.attachments.isEmpty())
            if (!needsRetry) break
            if (attempt < MMS_DOWNLOAD_MAX_RETRIES) {
                logsService.insert(
                    LogEntry.Priority.DEBUG,
                    MODULE_NAME,
                    "MMS content incomplete (id=$mmsId, sender=${message.sender}, attachments=${message.attachments.size}), " +
                            "retrying in ${MMS_DOWNLOAD_RETRY_DELAY_MS}ms (attempt $attempt/$MMS_DOWNLOAD_MAX_RETRIES)",
                )
                Thread.sleep(MMS_DOWNLOAD_RETRY_DELAY_MS)
            }
        }

        message?.let { msg ->
            logOmittedParts(msg)

            receiverSvc.process(
                context,
                InboxMessage.MMS(
                    mmsId.toString(),
                    msg.body,
                    msg.subject,
                    msg.attachments.map {
                        InboxMessage.MMS.Attachment(
                            it.partId,
                            it.contentType,
                            it.name,
                            it.size,
                            it.data,
                            it.omitted,
                        )
                    },
                    msg.sender,
                    msg.date,
                    msg.subscriptionId
                ),
                true,
            )
        }
    }

    private fun logOmittedParts(message: MmsContentReader.MmsMessage) {
        val limit = receiverSettings.mmsMaxInlineAttachmentBytes

        if (message.textOmitted) {
            logsService.insert(
                LogEntry.Priority.WARN,
                MODULE_NAME,
                "MMS text part exceeds the inline limit and was skipped (id=${message.id})",
                mapOf("mmsId" to message.id, "limit" to limit),
            )
        }

        message.attachments.filter { it.omitted }.forEach { attachment ->
            logsService.insert(
                LogEntry.Priority.WARN,
                MODULE_NAME,
                "MMS attachment exceeds the inline limit and was skipped " +
                        "(id=${message.id}, partId=${attachment.partId})",
                mapOf(
                    "mmsId" to message.id,
                    "partId" to attachment.partId,
                    "size" to (attachment.size ?: -1L),
                    "limit" to limit,
                ),
            )
        }
    }

    companion object {
        private val MMS_URI = Uri.parse("content://mms")
        private const val MMS_DOWNLOAD_MAX_RETRIES = 3
        private const val MMS_DOWNLOAD_RETRY_DELAY_MS = 1500L
    }
}
