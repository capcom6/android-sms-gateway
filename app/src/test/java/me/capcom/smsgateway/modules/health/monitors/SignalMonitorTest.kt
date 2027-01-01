package me.capcom.smsgateway.modules.health.monitors

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class SignalMonitorTest {
    @Test
    fun `strongest cell supplies both level and dbm`() {
        val weak = FakeCell(cellLevel = 1, cellDbm = -110)
        val strongest = FakeCell(cellLevel = 4, cellDbm = -67)
        val moderate = FakeCell(cellLevel = 2, cellDbm = -90)

        val selected = selectStrongestCell(listOf(weak, moderate, strongest)) { it.cellLevel }

        assertSame(strongest, selected)
        assertEquals(4, selected?.cellLevel)
        assertEquals(-67, selected?.cellDbm)
    }

    @Test
    fun `selection does not depend on cell order`() {
        val weak = FakeCell(cellLevel = 1, cellDbm = -110)
        val strongest = FakeCell(cellLevel = 4, cellDbm = -67)
        val moderate = FakeCell(cellLevel = 2, cellDbm = -90)

        val selected = selectStrongestCell(listOf(strongest, weak, moderate)) { it.cellLevel }

        assertSame(strongest, selected)
    }

    @Test
    fun `empty readings select no cell`() {
        assertNull(selectStrongestCell(emptyList<FakeCell>()) { it.cellLevel })
    }

    private data class FakeCell(
        val cellLevel: Int,
        val cellDbm: Int,
    )
}
