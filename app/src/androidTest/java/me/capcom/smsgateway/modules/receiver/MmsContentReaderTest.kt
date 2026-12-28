package me.capcom.smsgateway.modules.receiver

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assume
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Exercises [MmsContentReader.read] end to end through its public API with a
 * fake provider: the address rules (FROM/TO/CC grouping, sender removal,
 * token/blank filtering), the `thread_id` column not shifting `sub_id`, and
 * the parts cursor shape (inline text via the `text` column).
 *
 * [ContentResolver.query] is final, so the fake sits behind
 * `ContentResolver.wrap` as a plain [ContentProvider].
 */
@RunWith(AndroidJUnit4::class)
class MmsContentReaderTest {

    @Before
    fun requireWrapApi() {
        // ContentResolver.wrap requires API 29; the app supports API 23 onward,
        // so skip on older devices instead of failing with NoSuchMethodError.
        Assume.assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
    }

    @Test
    fun readsGroupAddressesAndKeepsSubscriptionIdAligned() {
        val context = fakeContext(
            header = headerRow(
                subject = "Photos",
                dateSeconds = 1_700_000_000L,
                messageId = "<id1@example.com>",
                transactionId = null,
                threadId = 42L,
                subscriptionId = 1,
            ),
            addresses = listOf(
                "+15550009999" to ADDR_FROM,
                "+15551234567" to ADDR_TO,
                "+15550007777" to ADDR_CC,
                "insert-address-token" to ADDR_TO,
                "" to ADDR_TO,
                "  " to ADDR_CC,
                " +15550006666 " to ADDR_TO,
                "+15551234567" to ADDR_TO,
                "+15550009999" to ADDR_CC,
            ),
            parts = listOf(textPart("Hi!")),
        )

        val message = MmsContentReader.read(context, 42L, MAX_INLINE)

        assertNotNull(message)
        message!!
        assertEquals("+15550009999", message.sender)
        assertEquals(listOf("+15550006666", "+15551234567"), message.recipients)
        assertEquals(listOf("+15550007777"), message.ccRecipients)
        assertEquals(42L, message.threadId)
        assertEquals(1, message.subscriptionId)
        assertEquals("Hi!", message.body)
        assertEquals("<id1@example.com>", message.messageId)
    }

    @Test
    fun missingThreadIdStaysNullWithoutShiftingSubscriptionId() {
        val context = fakeContext(
            header = headerRow(
                subject = "Photos",
                dateSeconds = 1_700_000_000L,
                messageId = null,
                transactionId = null,
                threadId = null,
                subscriptionId = 1,
            ),
            addresses = listOf("+15550009999" to ADDR_FROM, "+15551234567" to ADDR_TO),
            parts = listOf(textPart("Hi!")),
        )

        val message = MmsContentReader.read(context, 42L, MAX_INLINE)

        assertNotNull(message)
        assertNull(message!!.threadId)
        assertEquals(1, message.subscriptionId)
    }

    @Test
    fun failedAddressQueryLeavesTheRestIntact() {
        val context = fakeContext(
            header = headerRow(
                subject = "Photos",
                dateSeconds = 1_700_000_000L,
                messageId = null,
                transactionId = null,
                threadId = 42L,
                subscriptionId = 1,
            ),
            addresses = null,
            parts = listOf(textPart("Hi!")),
        )

        val message = MmsContentReader.read(context, 42L, MAX_INLINE)

        assertNotNull(message)
        message!!
        assertEquals("unknown", message.sender)
        assertEquals(emptyList<String>(), message.recipients)
        assertEquals(emptyList<String>(), message.ccRecipients)
        assertEquals("Hi!", message.body)
    }

    @Test
    fun preLollipopMr1ProjectionHasNoSubscriptionId() {
        // Below API 22 the projection has five columns (no sub_id); the size
        // guard must leave subscriptionId null and still read thread_id.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) return

        val context = fakeContext(
            header = headerRow(
                subject = "Photos",
                dateSeconds = 1_700_000_000L,
                messageId = null,
                transactionId = null,
                threadId = 42L,
                subscriptionId = 1,
            ),
            addresses = listOf("+15550009999" to ADDR_FROM, "+15551234567" to ADDR_TO),
            parts = listOf(textPart("Hi!")),
        )

        val message = MmsContentReader.read(context, 42L, MAX_INLINE)

        assertNotNull(message)
        assertEquals(42L, message!!.threadId)
        assertNull(message.subscriptionId)
    }

    private fun fakeContext(
        header: Cursor,
        addresses: List<Pair<String, Int>>?,
        parts: List<List<Any?>>,
    ): Context {
        val appContext: Context = ApplicationProvider.getApplicationContext()
        val provider = FakeProvider(header, addresses, partsCursor(parts))
        val resolver = android.content.ContentResolver.wrap(provider)
        return object : ContextWrapper(appContext) {
            override fun getContentResolver() = resolver
        }
    }

    private fun headerRow(
        subject: String?,
        dateSeconds: Long,
        messageId: String?,
        transactionId: String?,
        threadId: Long?,
        subscriptionId: Int,
    ): Cursor {
        val columns = mutableListOf("sub", "date", "m_id", "tr_id", "thread_id")
        val values = mutableListOf<Any?>(subject, dateSeconds, messageId, transactionId, threadId)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) {
            columns += "sub_id"
            values += subscriptionId
        }
        return MatrixCursor(columns.toTypedArray()).apply { addRow(values) }
    }

    private fun textPart(text: String): List<Any?> =
        listOf(1L, "text/plain", text, null, null, null, null)

    private fun partsCursor(rows: List<List<Any?>>): Cursor =
        MatrixCursor(arrayOf("_id", "ct", "text", "name", "fn", "cl", "_data")).apply {
            rows.forEach { addRow(it) }
        }

    private class FakeProvider(
        private val header: Cursor,
        private val addresses: List<Pair<String, Int>>?,
        private val parts: Cursor,
    ) : ContentProvider() {

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor? {
            val path = uri.path.orEmpty()
            return when {
                path.endsWith("/addr") -> addresses?.let { rows ->
                    MatrixCursor(arrayOf("address", "type")).apply {
                        rows.forEach { (address, type) -> addRow(arrayOf<Any?>(address, type)) }
                    }
                } ?: throw SecurityException("address provider denied")

                path.endsWith("/part") -> parts
                else -> header
            }
        }

        override fun getType(uri: Uri): String? = null

        override fun insert(uri: Uri, values: ContentValues?): Uri? = null

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0
    }

    private companion object {
        const val ADDR_FROM = 137
        const val ADDR_TO = 151
        const val ADDR_CC = 130
        const val MAX_INLINE = 1_048_576L
    }
}
