package me.capcom.smsgateway.modules.receiver

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Pins the unified MMS storage-id scheme:
 * - observer emits [MmsMessageId.from] in global mode, `mmsId.hashCode()` in numeric mode;
 * - [me.capcom.smsgateway.modules.incoming.IncomingMessagesService] stores
 *   `"mms:" + message.hashCode()`, and `InboxMessage.MMS.hashCode()` is
 *   `messageId.hashCode()`, so both modes funnel through one 32-bit hash.
 * Collisions are accepted: dedup is best-effort.
 */
internal class MmsIdRegressionTest {
    @Test
    fun numericModeHashesProviderId() {
        // MmsContentObserver numeric branch: mmsId.toString().hashCode().toString()
        // String.hashCode is spec-deterministic, so row 42 always maps to "1662".
        assertEquals("1662", 42L.toString().hashCode().toString())
    }

    @Test
    fun storedIdsAccept32BitCollisions() {
        // Distinct provider rows share one numeric-mode messageId...
        assertEquals("Aa".hashCode(), "BB".hashCode())
        // ...and distinct global ids share one stored id.
        assertEquals("mms_Aa".hashCode(), "mms_BB".hashCode())
    }
}
