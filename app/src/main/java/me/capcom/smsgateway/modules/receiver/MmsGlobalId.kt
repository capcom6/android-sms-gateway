package me.capcom.smsgateway.modules.receiver

import me.capcom.smsgateway.modules.receiver.data.InboxMessage
import java.security.MessageDigest

fun MmsContentReader.MmsMessage.toInboxMessage(): InboxMessage.MMS = InboxMessage.MMS(
    messageId = messageId,
    transactionId = transactionId,
    body = body,
    subject = subject,
    attachments = attachments.map {
        InboxMessage.MMS.Attachment(
            partId = it.partId,
            contentType = it.contentType,
            name = it.name,
            size = it.size,
            data = it.data,
            omitted = it.omitted,
        )
    },
    recipients = recipients,
    ccRecipients = ccRecipients,
    threadId = threadId,
    address = sender,
    date = date,
    subscriptionId = subscriptionId,
    providerId = id,
)

internal fun hashHex(canonical: String, bytes: Int): String {
    val digest = MessageDigest.getInstance("SHA-256")
        .digest(canonical.toByteArray(Charsets.UTF_8))
    return digest.copyOf(bytes).joinToString("") { "%02x".format(it) }
}

/**
 * Key shared by `mms:received` and `mms:downloaded`: prefers the carrier
 * `Message-ID` (present on both PDUs when the MMSC supplies it), then the
 * `transaction-id`. Returns null when neither header carries a value.
 *
 * When both events see the same `Message-ID`, their ids differ only by
 * prefix (`mms-header:` / `mms:`), so consumers can pair them. The fallbacks
 * are per-event (notify vs retrieve transaction) and do not pair.
 */
internal fun headerKey(messageId: String?, transactionId: String?): String? =
    (messageId?.takeIf { it.isNotBlank() } ?: transactionId?.takeIf { it.isNotBlank() })
        ?.let { hashHex(encode(it), 12) }

internal fun encode(vararg values: String?): String = values.joinToString("") { value ->
    val text = value.orEmpty()
    "${text.length}:$text"
}
