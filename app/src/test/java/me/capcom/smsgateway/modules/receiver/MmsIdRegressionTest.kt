package me.capcom.smsgateway.modules.receiver

import me.capcom.smsgateway.modules.incoming.legacyMmsInboxId
import me.capcom.smsgateway.modules.receiver.MmsContentReader.MmsMessage
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Date

/**
 * Pins the MMS ID contract: the public `messageId` is also the inbox id and
 * the attachment key, with no hash or prefix. Rows saved by earlier versions
 * used `mms:` + hashCode(messageId); [legacyMmsInboxId] keeps them dedupable.
 */
internal class MmsIdRegressionTest {
    @Test
    fun numericModeKeepsProviderRowId() {
        assertEquals("42", message(42L).localId())
    }

    @Test
    fun legacyInboxIdRemainsRecognizable() {
        assertEquals("mms:1662", legacyMmsInboxId(message(42L).localId()))
    }

    private fun message(id: Long) = MmsMessage(
        id = id,
        sender = "+15550009999",
        subject = null,
        body = "Hi!",
        date = Date(1_700_000_000_000L),
        attachments = emptyList(),
        subscriptionId = null,
    )
}
