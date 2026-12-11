package me.capcom.smsgateway.modules.receiver

import android.net.Uri
import android.os.Build
import android.provider.Telephony
import me.capcom.smsgateway.modules.logs.db.LogEntry
import me.capcom.smsgateway.modules.receiver.data.InboxMessage
import org.koin.core.component.inject
import java.util.Date

/**
 * Fallback SMS ingest for carriers / device configurations where the
 * `SMS_RECEIVED` broadcast is intercepted upstream (e.g. Verizon on Pixel
 * routes inbound SMS through a vendor CarrierMessagingService and the
 * broadcast is never delivered — but the row still lands in
 * `content://sms/inbox`).
 *
 * Watches the inbox content provider, picks up rows with `_id` above a
 * high-water mark, and feeds them through `ReceiverService.process`.
 */
class SmsContentObserver : BaseContentObserver(Uri.parse("content://sms"), "SMS inbox") {
    private val storage: StateStorage by inject()
    private val receiverSvc: ReceiverService by inject()

    override fun initializeHighWaterMark() {
        if (storage.smsLastProcessedID == 0L) {
            storage.smsLastProcessedID =
                queryMax(Telephony.Sms.Inbox.CONTENT_URI, Telephony.Sms._ID) ?: 0
        }
    }

    override fun processNewMessages() {
        val mark = storage.smsLastProcessedID

        val projection = mutableListOf(
            Telephony.Sms._ID,
            Telephony.Sms.ADDRESS,
            Telephony.Sms.DATE_SENT,
            Telephony.Sms.BODY,
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) {
            projection += Telephony.Sms.SUBSCRIPTION_ID
        }

        val cursor = query(
            Telephony.Sms.Inbox.CONTENT_URI,
            projection.toTypedArray(),
            Telephony.Sms._ID + " > ?",
            arrayOf(mark.toString()),
            Telephony.Sms._ID + " ASC",
        ) ?: return

        cursor.use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                val address = c.getString(1) ?: ""
                val date = Date(c.getLong(2))
                val body = c.getString(3) ?: ""
                val subId = if (projection.size > 4) {
                    c.getInt(4).takeIf { it >= 0 }
                } else {
                    null
                }

                try {
                    receiverSvc.process(
                        context,
                        InboxMessage.Text(body, address, date, subId),
                        true,
                    )
                } catch (e: Exception) {
                    logsService.insert(
                        LogEntry.Priority.ERROR,
                        MODULE_NAME,
                        "Failed processing inbox SMS (id=$id)",
                        mapOf("smsId" to id, "error" to (e.message ?: e.toString())),
                    )
                }
                storage.smsLastProcessedID = id
            }
        }
    }
}
