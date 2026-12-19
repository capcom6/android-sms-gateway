package me.capcom.smsgateway.modules.receiver

import me.capcom.smsgateway.modules.receiver.data.SmsSentHighWaterMark
import me.capcom.smsgateway.modules.settings.KeyValueStorage
import me.capcom.smsgateway.modules.settings.get

class StateStorage(
    private val storage: KeyValueStorage,
) {
    var mmsLastProcessedID: Long
        get() = storage.get<Long>(MMS_LAST_PROCESSED_ID) ?: 0
        set(value) = storage.set(MMS_LAST_PROCESSED_ID, value)

    var smsLastProcessedID: Long
        get() = storage.get<Long>(SMS_LAST_PROCESSED_ID) ?: 0
        set(value) = storage.set(SMS_LAST_PROCESSED_ID, value)

    var smsSentHighWaterMark: SmsSentHighWaterMark?
        get() = storage.get<SmsSentHighWaterMark>(SMS_SENT_HIGH_WATER_MARK)
        set(value) = storage.set(SMS_SENT_HIGH_WATER_MARK, value)

    companion object {
        private val PREFIX = "state."

        private val MMS_LAST_PROCESSED_ID = PREFIX + "last_processed_id"
        private val SMS_LAST_PROCESSED_ID = PREFIX + "sms_last_processed_id"
        private val SMS_SENT_HIGH_WATER_MARK = PREFIX + "sms_sent_high_water_mark"
    }
}