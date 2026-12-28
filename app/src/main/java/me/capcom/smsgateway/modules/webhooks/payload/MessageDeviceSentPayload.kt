package me.capcom.smsgateway.modules.webhooks.payload

import java.util.Date

class MessageDeviceSentPayload(
    messageId: String,
    sender: String?,
    recipient: String,
    simNumber: Int?,
    val message: String,
    val sentAt: Date,
) : MessageEventPayload(messageId, sender, recipient, simNumber, recipient)
