package me.capcom.smsgateway.modules.receiver

import me.capcom.smsgateway.modules.incoming.localMmsId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

internal class MmsIdRegressionTest {
    @Test
    fun globalIdsAvoid32BitCollisions() {
        assertEquals("mms_Aa".hashCode(), "mms_BB".hashCode())

        assertNotEquals(localMmsId("mms_Aa"), localMmsId("mms_BB"))
    }

    @Test
    fun legacyNumericIdsKeepHashedLocalId() {
        assertEquals("mms:" + "42".hashCode(), localMmsId("42"))
    }
}
