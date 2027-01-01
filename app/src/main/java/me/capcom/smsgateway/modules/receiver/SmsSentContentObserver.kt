package me.capcom.smsgateway.modules.receiver

import android.net.Uri
import android.os.Build
import android.provider.Telephony
import me.capcom.smsgateway.modules.logs.db.LogEntry
import me.capcom.smsgateway.modules.receiver.data.SentMessage
import me.capcom.smsgateway.modules.receiver.data.SmsSentHighWaterMark
import org.koin.core.component.inject
import java.util.Date

/**
 * Picks up SMS that other apps on the device sent and feeds them through
 * `ReceiverService.processDeviceSent`.
 *
 * The sent box reuses a deleted row's `_id` and can hold rows dated earlier
 * than ones already seen, so a row is new when either its `_id` or its `date`
 * is above the high-water mark.
 */
class SmsSentContentObserver : BaseContentObserver(Uri.parse("content://sms"), "SMS sent box") {
    private val storage: StateStorage by inject()
    private val receiverSvc: ReceiverService by inject()

    override fun initializeHighWaterMark() {
        if (storage.smsSentHighWaterMark != null) {
            return
        }

        val id = queryMax(Telephony.Sms.Sent.CONTENT_URI, Telephony.Sms._ID) ?: return
        val date = queryMax(Telephony.Sms.Sent.CONTENT_URI, Telephony.Sms.DATE) ?: return
        storage.smsSentHighWaterMark = SmsSentHighWaterMark(id, date)
    }

    override fun processNewMessages() {
        // Retry a first-start read that failed, so the observer is not left inert.
        var mark = storage.smsSentHighWaterMark ?: run {
            initializeHighWaterMark()
            return
        }

        val projection = mutableListOf(
            Telephony.Sms._ID,
            Telephony.Sms.ADDRESS,
            Telephony.Sms.DATE,
            Telephony.Sms.BODY,
            Telephony.Sms.CREATOR,
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) {
            projection += Telephony.Sms.SUBSCRIPTION_ID
        }

        val cursor = query(
            Telephony.Sms.Sent.CONTENT_URI,
            projection.toTypedArray(),
            "${Telephony.Sms._ID} > ? OR ${Telephony.Sms.DATE} > ?",
            arrayOf(mark.id.toString(), mark.date.toString()),
            Telephony.Sms._ID + " ASC",
        ) ?: return

        cursor.use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                val date = c.getLong(2)

                // Self-sent rows are dropped here, before any webhook work,
                // but still advance the mark below so later scans converge.
                if (c.getString(4) != context.packageName) {
                    val message = SentMessage(
                        id = id,
                        address = c.getString(1) ?: "",
                        body = c.getString(3) ?: "",
                        date = Date(date),
                        subscriptionId = if (projection.size > 5) {
                            c.getInt(5).takeIf { it >= 0 }
                        } else {
                            null
                        },
                    )

                    try {
                        receiverSvc.processDeviceSent(context, message)
                    } catch (e: Exception) {
                        logsService.insert(
                            LogEntry.Priority.ERROR,
                            MODULE_NAME,
                            "Failed processing sent SMS (id=$id)",
                            mapOf("smsId" to id, "error" to (e.message ?: e.toString())),
                        )
                    }
                }

                mark = SmsSentHighWaterMark(maxOf(mark.id, id), maxOf(mark.date, date))
                storage.smsSentHighWaterMark = mark
            }
        }
    }
}
