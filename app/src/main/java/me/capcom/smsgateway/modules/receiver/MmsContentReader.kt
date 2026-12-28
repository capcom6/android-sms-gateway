package me.capcom.smsgateway.modules.receiver

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.Build
import android.util.Base64
import android.util.Log
import androidx.core.database.getLongOrNull
import java.io.IOException
import java.nio.charset.Charset
import java.util.Date

object MmsContentReader {

    data class MmsMessage(
        val id: Long,
        val sender: String,
        val subject: String?,
        val body: String?,
        val date: Date,
        val attachments: List<MmsAttachment>,
        val subscriptionId: Int?,
        val textOmitted: Boolean = false,
        /**
         * TO addresses excluding the sender. Feeds the content-digest
         * fallback id, so it must stay TO-only: widening it to TO + CC would
         * change the id of already-saved messages and duplicate them on
         * refresh. CC rides separately in [ccRecipients].
         */
        val recipients: List<String> = emptyList(),
        /** CC addresses excluding the sender; payload only, never part of the identity. */
        val ccRecipients: List<String> = emptyList(),
        /** Carrier `Message-ID` header (`m_id`), when the provider row carries one. */
        val messageId: String? = null,
        /** MMS `transaction-id` header (`tr_id`), when the provider row carries one. */
        val transactionId: String? = null,
        /** Device-local conversation id (`thread_id`), when the provider reports one. */
        val threadId: Long? = null,
    )

    data class MmsAttachment(
        val partId: Long,
        val contentType: String,
        val name: String?,
        val size: Long?,
        val data: String?,
        val omitted: Boolean = false,
    )

    private data class PartContent(
        val data: String?,
        val omitted: Boolean,
    )

    private data class TextContent(
        val text: String?,
        val omitted: Boolean,
    )

    /**
     * Bound for reading a `text/plain` part stored in `_data`. Deliberately
     * independent of the attachment inline limit so that setting the
     * attachment limit to `0` does not remove the message body.
     */
    private const val BODY_MAX_INLINE_BYTES = 1_048_576L

    /**
     * @param maxInlineBytes maximum size of a part that may be inlined into the
     * message, larger parts are reported as omitted
     */
    fun read(context: Context, mmsId: Long, maxInlineBytes: Long): MmsMessage? {
        val resolver = context.contentResolver

        // 1. Message-level fields
        val mmsUri = Uri.parse("content://mms/$mmsId")
        val projection = mutableListOf("sub", "date", "m_id", "tr_id", "thread_id")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) {
            projection += "sub_id"
        }

        val mmsCursor = resolver.query(
            mmsUri,
            projection.toTypedArray(),
            null, null, null
        ) ?: return null

        val subject: String?
        val date: Date
        val messageId: String?
        val transactionId: String?
        val subscriptionId: Int?
        val threadId: Long?
        mmsCursor.use { c ->
            if (!c.moveToFirst()) return null
            subject = recoverSubjectEncoding(c.getString(0))
            // MMS dates are in seconds, not milliseconds
            date = Date(c.getLong(1) * 1000)
            messageId = c.getString(2)?.takeIf { it.isNotBlank() }
            transactionId = c.getString(3)?.takeIf { it.isNotBlank() }
            threadId = c.getLongOrNull(4)?.takeIf { it > 0 }
            subscriptionId = when {
                projection.size > 5 -> c.getInt(5).takeIf { it >= 0 }
                else -> null
            }
        }

        // 2. Addresses: sender (FROM) and, for a group MMS, the rest of the
        // conversation (TO + CC); the device's own number is usually among them.
        val addresses = readAddresses(resolver, mmsId)
        val sender = addresses.from.firstOrNull() ?: "unknown"
        val recipients = normalizeAddresses(addresses.to, sender)
        val ccRecipients = normalizeAddresses(addresses.cc, sender)

        // 3. Parts (body text + attachment metadata)
        val partUri = Uri.parse("content://mms/$mmsId/part")
        val partCursor = resolver.query(
            partUri,
            arrayOf("_id", "ct", "text", "name", "fn", "cl", "_data"),
            null, null, "_id"
        )

        val bodyParts = mutableListOf<String>()
        val attachments = mutableListOf<MmsAttachment>()
        var textOmitted = false

        partCursor?.use { c ->
            while (c.moveToNext()) {
                val partId = c.getLong(0)
                val contentType = c.getString(1) ?: continue
                val mimeType = contentType.substringBefore(";").trim()

                if (mimeType.equals("text/plain", ignoreCase = true)) {
                    val inlineText = c.getString(2)
                    val content = if (c.getString(6) != null) {
                        readTextPart(resolver, partId, contentType, BODY_MAX_INLINE_BYTES)
                    } else {
                        TextContent(text = inlineText, omitted = false)
                    }

                    val text = when {
                        content.omitted -> null
                        content.text != null -> content.text
                        else -> inlineText
                    }

                    if (content.omitted) {
                        textOmitted = true
                    }

                    if (!text.isNullOrBlank()) {
                        bodyParts.add(text)
                    }

                    continue
                }

                if (!mimeType.equals("application/smil", ignoreCase = true)) {
                    val name = c.getString(3)
                        ?: c.getString(4)
                        ?: c.getString(5)
                    val dataPath = c.getString(6)
                    val size = readPartSize(resolver, partId, dataPath)

                    val content = if (size != null && size > maxInlineBytes) {
                        PartContent(data = null, omitted = true)
                    } else {
                        readPartData(resolver, partId, maxInlineBytes)
                    }

                    attachments.add(
                        MmsAttachment(
                            partId = partId,
                            contentType = contentType,
                            name = name,
                            size = size,
                            data = content.data,
                            omitted = content.omitted,
                        )
                    )
                }
            }
        }

        return MmsMessage(
            id = mmsId,
            sender = sender,
            subject = subject,
            body = bodyParts.joinToString("\n").takeIf { it.isNotEmpty() },
            date = date,
            attachments = attachments,
            subscriptionId = subscriptionId,
            textOmitted = textOmitted,
            recipients = recipients,
            ccRecipients = ccRecipients,
            messageId = messageId,
            transactionId = transactionId,
            threadId = threadId,
        )
    }

    private data class MmsAddresses(
        val from: List<String>,
        val to: List<String>,
        val cc: List<String>,
    )

    /**
     * Reads every address of an MMS in one query, grouped by type
     * (137 = FROM, 151 = TO, 130 = CC). Blanks and the framework's
     * `insert-address-token` placeholder are dropped. A failed query is logged
     * and yields no addresses.
     */
    private fun readAddresses(resolver: ContentResolver, mmsId: Long): MmsAddresses {
        val addrUri = Uri.parse("content://mms/$mmsId/addr")
        val byType = mutableMapOf<Int, MutableList<String>>()
        try {
            resolver.query(
                addrUri,
                arrayOf("address", "type"),
                "type IN ($ADDR_TYPE_FROM, $ADDR_TYPE_TO, $ADDR_TYPE_CC)",
                null, null
            )?.use { c ->
                while (c.moveToNext()) {
                    val address = c.getString(0)?.trim()
                    if (address.isNullOrEmpty()) continue
                    if (address.equals(ADDRESS_TOKEN, ignoreCase = true)) continue
                    byType.getOrPut(c.getInt(1)) { mutableListOf() }.add(address)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to read MMS addresses from $addrUri", e)
        }

        return MmsAddresses(
            from = byType[ADDR_TYPE_FROM].orEmpty(),
            to = byType[ADDR_TYPE_TO].orEmpty(),
            cc = byType[ADDR_TYPE_CC].orEmpty(),
        )
    }

    /**
     * One address class (TO or CC) other than the sender: trimmed, deduped
     * and sorted. Called per class so the TO set stays the digest identity
     * and CC never enters it.
     */
    private fun normalizeAddresses(addresses: List<String>, sender: String): List<String> =
        addresses
            .map { it.trim() }
            .filter { it.isNotEmpty() && it != sender }
            .distinct()
            .sorted()

    private const val TAG = "MmsContentReader"
    private const val ADDRESS_TOKEN = "insert-address-token"
    private const val ADDR_TYPE_FROM = 137
    private const val ADDR_TYPE_TO = 151
    private const val ADDR_TYPE_CC = 130

    private fun readPartSize(resolver: ContentResolver, partId: Long, dataPath: String?): Long? {
        val sizeFromProvider = try {
            resolver.openFileDescriptor(Uri.parse("content://mms/part/$partId"), "r")?.use { pfd ->
                pfd.statSize
            }
        } catch (_: Exception) {
            null
        }

        if (sizeFromProvider != null && sizeFromProvider >= 0L) {
            return sizeFromProvider
        }

        return dataPath?.let {
            try {
                java.io.File(it).length()
            } catch (_: Exception) {
                null
            }
        }
    }


    private fun readPartData(resolver: ContentResolver, partId: Long, maxInlineBytes: Long): PartContent {
        return try {
            val input = resolver.openInputStream(Uri.parse("content://mms/part/$partId"))
                ?: return PartContent(data = null, omitted = false)

            input.use { stream ->
                val result = BoundedStreamReader.read(stream, inlineLimit(maxInlineBytes))
                val bytes = result.bytes
                when {
                    result.truncated -> PartContent(data = null, omitted = true)
                    bytes == null || bytes.isEmpty() -> PartContent(data = null, omitted = false)
                    else -> PartContent(
                        data = Base64.encodeToString(bytes, Base64.NO_WRAP),
                        omitted = false,
                    )
                }
            }
        } catch (_: Exception) {
            PartContent(data = null, omitted = false)
        }
    }

    private fun readTextPart(
        resolver: ContentResolver,
        partId: Long,
        contentType: String?,
        maxInlineBytes: Long
    ): TextContent {
        return try {
            val input = resolver.openInputStream(Uri.parse("content://mms/part/$partId"))
                ?: return TextContent(text = null, omitted = false)

            input.use { stream ->
                val result = BoundedStreamReader.read(stream, inlineLimit(maxInlineBytes))
                val bytes = result.bytes
                when {
                    result.truncated -> TextContent(text = null, omitted = true)
                    bytes == null || bytes.isEmpty() -> TextContent(text = null, omitted = false)
                    else -> TextContent(
                        text = String(bytes, parseCharset(contentType)),
                        omitted = false,
                    )
                }
            }
        } catch (_: IOException) {
            TextContent(text = null, omitted = false)
        }
    }

    private fun inlineLimit(maxInlineBytes: Long): Int {
        return maxInlineBytes.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
    }

    private fun parseCharset(contentType: String?): Charset {
        if (contentType == null) return Charsets.UTF_8

        val parts = contentType.split(";").map { it.trim() }
        for (part in parts) {
            if (part.startsWith("charset=", ignoreCase = true)) {
                val charsetName =
                    part.substringAfter("=").trim().removeSurrounding("\"").removeSurrounding("'")
                return try {
                    Charset.forName(charsetName)
                } catch (_: IllegalArgumentException) {
                    Charsets.UTF_8
                }
            }
        }
        return Charsets.UTF_8
    }

    /**
     * Attempts to recover from common content provider charset mis-decoding.
     *
     * The MMS `sub` column is decoded by the Android telephony framework. On some
     * devices/carriers, non-ASCII subjects (e.g., Korean, Japanese, Chinese) are
     * decoded with the wrong charset (typically ISO-8859-1 instead of UTF-8),
     * producing garbled text instead of the correct subject.
     *
     * This heuristic detects such mis-decoding and attempts recovery by re-encoding
     * the garbled string as ISO-8859-1 bytes, then decoding those bytes as UTF-8.
     */
    private fun recoverSubjectEncoding(subject: String?): String? {
        if (subject == null || subject.isEmpty()) return subject

        if (isLikelyMisEncoded(subject)) {
            return try {
                val recovered = String(subject.toByteArray(Charsets.ISO_8859_1), Charsets.UTF_8)
                // Only use the recovered version if it looks like valid text
                // (no replacement chars and has at least some non-ASCII content)
                if (!recovered.contains('\uFFFD') && recovered != subject) recovered else subject
            } catch (_: Exception) {
                subject
            }
        }

        return subject
    }

    /**
     * Heuristic to detect text that was decoded with the wrong charset (typically
     * ISO-8859-1 instead of UTF-8). Counts UTF-8 lead bytes and continuation bytes.
     *
     * Note: this can false-positive on valid ISO-8859-1 subjects containing multi-byte
     * Latin-1 characters (e.g., U+00C2–U+00EF) paired with continuation-range characters
     * (U+0080–U+00BF). The risk is low because such byte patterns are uncommon in
     * real-world subjects, and the recovery is guarded against replacement characters.
     */
    private fun isLikelyMisEncoded(text: String): Boolean {
        var leadByteCount = 0
        var highByteCount = 0
        for (ch in text) {
            if (ch.code in 0xC2..0xEF) leadByteCount++
            if (ch.code in 0x80..0xBF) highByteCount++
        }
        return leadByteCount >= 2 && highByteCount >= leadByteCount
    }
}
