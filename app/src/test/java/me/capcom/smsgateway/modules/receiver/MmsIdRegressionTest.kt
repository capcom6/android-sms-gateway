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

    @Test
    fun exportKeepsAnAlreadySavedLegacyId() {
        assertEquals(
            "42",
            mmsMessageIdForExport(
                "42", "mms_abc",
                globalEnabled = true, numericSaved = true, globalSaved = false,
            ),
        )
    }

    @Test
    fun exportKeepsAnAlreadySavedGlobalId() {
        assertEquals(
            "mms_abc",
            mmsMessageIdForExport(
                "42", "mms_abc",
                globalEnabled = false, numericSaved = false, globalSaved = true,
            ),
        )
    }

    @Test
    fun exportUsesCurrentSettingWhenNoRecordIsSaved() {
        assertEquals(
            "mms_abc",
            mmsMessageIdForExport(
                "42", "mms_abc",
                globalEnabled = true, numericSaved = false, globalSaved = false,
            ),
        )
        assertEquals(
            "42",
            mmsMessageIdForExport(
                "42", "mms_abc",
                globalEnabled = false, numericSaved = false, globalSaved = false,
            ),
        )
    }

    @Test
    fun exportUsesCurrentSettingWhenBothFormatsAreSaved() {
        assertEquals(
            "mms_abc",
            mmsMessageIdForExport(
                "42", "mms_abc",
                globalEnabled = true, numericSaved = true, globalSaved = true,
            ),
        )
        assertEquals(
            "42",
            mmsMessageIdForExport(
                "42", "mms_abc",
                globalEnabled = false, numericSaved = true, globalSaved = true,
            ),
        )
    }
}
