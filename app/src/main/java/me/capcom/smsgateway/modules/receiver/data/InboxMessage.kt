package me.capcom.smsgateway.modules.receiver.data

import me.capcom.smsgateway.modules.receiver.encode
import me.capcom.smsgateway.modules.receiver.hashHex
import me.capcom.smsgateway.modules.receiver.headerKey
import java.util.Arrays
import java.util.Date

sealed class InboxMessage(
    val address: String,
    val date: Date,
    val subscriptionId: Int?
) {
    abstract val id: String

    class Text(val text: String, address: String, date: Date, subscriptionId: Int?) :
        InboxMessage(address, date, subscriptionId) {
        override val id: String
            get() = "text:" + hashCode().toUInt().toString(16)

        override fun equals(other: Any?): Boolean {
            return super.equals(other) && (other as? Text)?.text == this.text
        }

        override fun hashCode(): Int {
            return 31 * super.hashCode() + text.hashCode()
        }
    }

    class Data(val data: ByteArray?, address: String, date: Date, subscriptionId: Int?) :
        InboxMessage(address, date, subscriptionId) {
        override val id: String
            get() = "data:" + hashCode().toUInt().toString(16)

        override fun equals(other: Any?): Boolean {
            return super.equals(other) && Arrays.equals((other as? Data)?.data, this.data)
        }

        override fun hashCode(): Int {
            return 31 * super.hashCode() + (data?.contentHashCode() ?: 0)
        }
    }

    class MmsHeaders(
        val messageId: String?,
        val transactionId: String,
        val subject: String?,
        val size: Long,
        val contentClass: String?,
        address: String,
        date: Date,
        subscriptionId: Int?
    ) : InboxMessage(address, date, subscriptionId) {
        override val id: String
            get() = "mms-header:" +
                (headerKey(messageId, transactionId) ?: hashHex(encode(transactionId), 12))

        override fun equals(other: Any?): Boolean {
            return other is MmsHeaders && other.transactionId == this.transactionId
        }

        override fun hashCode(): Int {
            return transactionId.hashCode()
        }
    }

    class MMS(
        /** Carrier `Message-ID` header (`m_id`), when the PDU carries one. */
        val messageId: String?,
        /** MMS `transaction-id` header (`tr_id`), when the PDU carries one. */
        val transactionId: String?,
        val body: String?,
        val subject: String?,
        val attachments: List<Attachment>,
        /**
         * TO recipients excluding the sender. Feeds the content-digest
         * fallback key, so it must stay TO-only: widening it to TO + CC
         * would change the id of already-saved messages and duplicate them
         * on refresh. CC rides separately in [ccRecipients].
         */
        val recipients: List<String>,
        /** CC recipients excluding the sender; payload only, never part of the identity. */
        val ccRecipients: List<String> = emptyList(),
        address: String,
        date: Date,
        subscriptionId: Int?,
        /**
         * Telephony provider `_id`, when known. Only used to probe the legacy
         * `mms:<_id.hashCode()>` inbox id during dedupe; never part of [id].
         */
        val providerId: Long? = null,
        /** Device-local conversation id (`thread_id`), when the provider reports one. */
        val threadId: Long? = null,
    ) : InboxMessage(address, date, subscriptionId) {
        class Attachment(
            val partId: Long,
            val contentType: String,
            val name: String?,
            val size: Long?,
            val data: String?,
            val omitted: Boolean = false,
        )

        override val id: String
            get() = "mms:" + (headerKey(messageId, transactionId) ?: contentDigest())

        /** TO + CC addresses for the payload: both sets merged, deduped across classes. */
        val allRecipients: List<String>
            get() = (recipients + ccRecipients).distinct().sorted()

        override fun equals(other: Any?): Boolean {
            return other is MMS && id == other.id
        }

        override fun hashCode(): Int {
            return id.hashCode()
        }

        /**
         * Fallback key when neither carrier header is present: SHA-256 of the
         * canonical encoding of sender, timestamp, subject, body, sorted TO
         * recipients ([recipients]) and sorted attachment metadata
         * (content type, name, size).
         */
        private fun contentDigest(): String {
            val parts = attachments
                .asSequence()
                .map { encode(it.contentType, it.name, it.size?.toString()) }
                .sorted()
                .joinToString("")

            val recipientKey = recipients
                .asSequence()
                .map { encode(it) }
                .sorted()
                .joinToString("")

            val canonical = encode(
                address,
                date.time.toString(),
                subject,
                body,
                recipientKey,
                parts,
            )

            return hashHex(canonical, 16)
        }
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is InboxMessage) return false

        if (address != other.address) return false
        if (date != other.date) return false
        return subscriptionId == other.subscriptionId
    }

    override fun hashCode(): Int {
        var result = address.hashCode()
        result = 31 * result + date.hashCode()
        result = 31 * result + (subscriptionId ?: 0)
        return result
    }
}
