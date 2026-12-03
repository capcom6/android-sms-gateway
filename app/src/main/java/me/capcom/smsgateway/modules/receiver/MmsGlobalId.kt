package me.capcom.smsgateway.modules.receiver

import java.security.MessageDigest

fun MmsContentReader.MmsMessage.localId(): String = id.toString().hashCode().toString()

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

    val digest = MessageDigest.getInstance("SHA-256")
        .digest(canonical.toByteArray(Charsets.UTF_8))
    return digest.copyOf(18).joinToString("") { "%02x".format(it) }
}

private fun encode(vararg values: String?): String = values.joinToString("") { value ->
    val text = value.orEmpty()
    "${text.length}:$text"
}
