package me.capcom.smsgateway.modules.receiver.data

import java.util.Date

class SentMessage(
    val id: Long,
    val address: String,
    val body: String,
    val date: Date,
    val subscriptionId: Int?,
    val creator: String?,
)

/**
 * Webhook id for a device-sent row: the raw row id and timestamp, so a row
 * that reuses a deleted row's `_id` still gets a different id.
 */
internal fun deviceSentMessageId(id: Long, date: Date): String = "$id:${date.time}"
