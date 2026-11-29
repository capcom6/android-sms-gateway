package me.capcom.smsgateway.modules.receiver

import java.security.MessageDigest

object MmsMessageId {
    fun from(message: MmsContentReader.MmsMessage): String {
        val parts = message.attachments
            .asSequence()
            .map { encode(it.contentType, it.name, it.size?.toString()) }
            .sorted()
            .joinToString("")

        val recipients = message.recipients
            .asSequence()
            .map { encode(it) }
            .sorted()
            .joinToString("")

        val canonical = encode(
            message.sender,
            message.date.time.toString(),
            message.subject,
            message.body,
            recipients,
            parts,
        )

        val digest = MessageDigest.getInstance("SHA-256")
            .digest(canonical.toByteArray(Charsets.UTF_8))
        return PREFIX + digest.copyOf(ID_BYTES).joinToString("") { "%02x".format(it) }
    }

    private fun encode(vararg values: String?): String = values.joinToString("") { value ->
        val text = value.orEmpty()
        "${text.length}:$text"
    }

    const val PREFIX = "mms_"
    private const val ID_BYTES = 16
}
