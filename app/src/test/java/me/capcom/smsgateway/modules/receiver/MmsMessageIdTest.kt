package me.capcom.smsgateway.modules.receiver

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Date

internal class MmsMessageIdTest {
    @Test
    fun sameContentProducesSameId() {
        assertEquals(message().globalId(), message().globalId())
    }

    @Test
    fun legacyIdPreservesProviderRowId() {
        assertEquals("42", message().localId())
    }

    @Test
    fun partOrderDoesNotChangeId() {
        val first = message().copy(
            attachments = listOf(part(1L, "image/jpeg", "photo.jpg"), part(2L, "text/plain", "note.txt")),
        )
        val second = message().copy(
            attachments = listOf(part(2L, "text/plain", "note.txt"), part(1L, "image/jpeg", "photo.jpg")),
        )

        assertEquals(first.globalId(), second.globalId())
    }

    @Test
    fun providerLocalFieldsDoNotChangeId() {
        val original = message()
        val changed = original.copy(
            id = original.id + 1,
            attachments = original.attachments.map {
                it.copy(partId = it.partId + 100, data = "other", omitted = !it.omitted)
            },
        )

        assertEquals(original.globalId(), changed.globalId())
    }

    @Test
    fun contentChangesChangeId() {
        val original = message().globalId()

        assertNotEquals(original, message().copy(sender = "+15550008888").globalId())
        assertNotEquals(original, message().copy(date = Date(2_000_000_000_000L)).globalId())
        assertNotEquals(original, message().copy(subject = "Other").globalId())
        assertNotEquals(original, message().copy(body = "Other").globalId())
        assertNotEquals(
            original,
            message().copy(attachments = listOf(part(3L, "image/png", "photo.png"))).globalId(),
        )
    }

    @Test
    fun delimiterLikeContentDoesNotCollide() {
        val first = message().copy(sender = "a\n3:bbb", subject = "x")
        val second = message().copy(sender = "a", subject = "3:bbb\nx")

        assertNotEquals(first.globalId(), second.globalId())
    }

    @Test
    fun recipientChangesId() {
        val original = message()

        assertNotEquals(
            original.globalId(),
            original.copy(recipients = listOf("+15551234568")).globalId(),
        )
    }

    @Test
    fun recipientOrderDoesNotChangeId() {
        val first = message().copy(recipients = listOf("+15551234567", "+15551234568"))
        val second = message().copy(recipients = listOf("+15551234568", "+15551234567"))

        assertEquals(first.globalId(), second.globalId())
    }

    @Test
    fun idHasHexShape() {
        val id = message().globalId()

        assertEquals(36, id.length)
        assertTrue(Regex("^[0-9a-f]{36}$").matches(id))
    }

    private fun message() = MmsContentReader.MmsMessage(
        id = 42L,
        sender = "+15550009999",
        subject = "Photos",
        body = "Hi!",
        date = Date(1_700_000_000_000L),
        attachments = listOf(part(3L, "image/jpeg", "photo.jpg", 38421L)),
        subscriptionId = 1,
        recipients = listOf("+15551234567"),
    )

    private fun part(
        partId: Long,
        contentType: String,
        name: String? = null,
        size: Long? = 1L,
    ) = MmsContentReader.MmsAttachment(
        partId = partId,
        contentType = contentType,
        name = name,
        size = size,
        data = "BASE64",
        omitted = false,
    )
}
