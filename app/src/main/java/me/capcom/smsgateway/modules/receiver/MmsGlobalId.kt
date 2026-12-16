package me.capcom.smsgateway.modules.receiver

import me.capcom.smsgateway.modules.receiver.data.InboxMessage
import java.security.MessageDigest

fun MmsContentReader.MmsMessage.toInboxMessage(): InboxMessage.MMS = InboxMessage.MMS(
    messageId = globalId(),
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
    address = sender,
    date = date,
    subscriptionId = subscriptionId,
)

fun MmsContentReader.MmsMessage.globalId(): String {
    val parts = attachments
        .asSequence()
        .map { encode(it.contentType, it.name, it.size?.toString()) }
        .sorted()
        .joinToString("")

    val recipients = recipients
        .asSequence()
        .map { encode(it) }
        .sorted()
        .joinToString("")

    val canonical = encode(
        sender,
        date.time.toString(),
        subject,
        body,
        recipients,
        parts,
    )

    return hashHex(canonical, 16)
}

internal fun hashHex(canonical: String, bytes: Int): String {
    val digest = MessageDigest.getInstance("SHA-256")
        .digest(canonical.toByteArray(Charsets.UTF_8))
    return digest.copyOf(bytes).joinToString("") { "%02x".format(it) }
}

internal fun encode(vararg values: String?): String = values.joinToString("") { value ->
    val text = value.orEmpty()
    "${text.length}:$text"
}
