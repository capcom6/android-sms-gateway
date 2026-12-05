package me.capcom.smsgateway.modules.receiver

import me.capcom.smsgateway.modules.receiver.MmsContentReader.MmsMessage
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Date

/**
 * Pins the MMS ID compatibility contract:
 * - numeric mode emits the provider row `_id` unchanged as `messageId`;
 * - [me.capcom.smsgateway.modules.incoming.IncomingMessagesService] stores
 *   `"mms:" + messageId.hashCode()`, the same key the pre-Global-ID
 *   `mmsInboxId` produced, so re-exporting a message saved before the upgrade
 *   still finds its existing inbox row.
 * Collisions in that 32-bit key are accepted: dedup is best-effort.
 */
internal class MmsIdRegressionTest {
    @Test
    fun numericModeKeepsProviderRowId() {
        assertEquals("42", message(42L).localId())
    }

    @Test
    fun storedIdMatchesLegacyInboxId() {
        assertEquals("mms:1662", "mms:" + message(42L).localId().hashCode())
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
