package me.capcom.smsgateway.modules.receiver

import me.capcom.smsgateway.modules.receiver.data.deviceSentMessageId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import java.util.Date

internal class DeviceSentMessageIdTest {
    @Test
    fun sameRowAndDateProduceSameId() {
        assertEquals(
            deviceSentMessageId(42L, Date(1_700_000_000_000L)),
            deviceSentMessageId(42L, Date(1_700_000_000_000L)),
        )
    }

    @Test
    fun reusedRowIdWithDifferentDateProducesDifferentId() {
        assertNotEquals(
            deviceSentMessageId(42L, Date(1_700_000_000_000L)),
            deviceSentMessageId(42L, Date(1_700_000_000_001L)),
        )
    }

    @Test
    fun differentRowIdsProduceDifferentId() {
        assertNotEquals(
            deviceSentMessageId(42L, Date(1_700_000_000_000L)),
            deviceSentMessageId(43L, Date(1_700_000_000_000L)),
        )
    }

    @Test
    fun idIsRowIdAndTimestamp() {
        assertEquals("42:1700000000000", deviceSentMessageId(42L, Date(1_700_000_000_000L)))
    }
}
