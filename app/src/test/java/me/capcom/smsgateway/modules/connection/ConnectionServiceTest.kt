package me.capcom.smsgateway.modules.connection

import android.telephony.CellSignalStrengthCdma
import android.telephony.CellSignalStrengthGsm
import android.telephony.CellSignalStrengthLte
import android.telephony.CellSignalStrengthNr
import android.telephony.CellSignalStrengthWcdma
import android.telephony.TelephonyManager
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Test

class ConnectionServiceTest {
    @Test
    fun `EVDO network types report 3G on CDMA readings`() {
        val networkTypes = listOf(
            TelephonyManager.NETWORK_TYPE_EVDO_0,
            TelephonyManager.NETWORK_TYPE_EVDO_A,
            TelephonyManager.NETWORK_TYPE_EVDO_B,
            TelephonyManager.NETWORK_TYPE_EHRPD,
        )

        for (networkType in networkTypes) {
            assertEquals(CellularNetworkType.Mobile3G, cellularNetworkTypeForCdma(networkType))
        }
    }

    @Test
    fun `NR reading wins over LTE regardless of list order`() {
        val lte = mockk<CellSignalStrengthLte>()
        val nr = mockk<CellSignalStrengthNr>()

        assertEquals(
            CellularNetworkType.Mobile5G,
            radioNetworkTypeFromCells(listOf(lte, nr), TelephonyManager.NETWORK_TYPE_LTE)
        )
        assertEquals(
            CellularNetworkType.Mobile5G,
            radioNetworkTypeFromCells(listOf(nr, lte), TelephonyManager.NETWORK_TYPE_LTE)
        )
    }

    @Test
    fun `highest generation present wins`() {
        val gsm = mockk<CellSignalStrengthGsm>()
        val wcdma = mockk<CellSignalStrengthWcdma>()
        val lte = mockk<CellSignalStrengthLte>()

        assertEquals(
            CellularNetworkType.Mobile4G,
            radioNetworkTypeFromCells(listOf(gsm, wcdma, lte), TelephonyManager.NETWORK_TYPE_LTE)
        )
        assertEquals(
            CellularNetworkType.Mobile3G,
            radioNetworkTypeFromCells(listOf(gsm, wcdma), TelephonyManager.NETWORK_TYPE_UMTS)
        )
        assertEquals(
            CellularNetworkType.Mobile2G,
            radioNetworkTypeFromCells(listOf(gsm), TelephonyManager.NETWORK_TYPE_GSM)
        )
    }

    @Test
    fun `CDMA reading uses data network type to distinguish EVDO`() {
        val cdma = mockk<CellSignalStrengthCdma>()

        assertEquals(
            CellularNetworkType.Mobile3G,
            radioNetworkTypeFromCells(listOf(cdma), TelephonyManager.NETWORK_TYPE_EVDO_A)
        )
        assertEquals(
            CellularNetworkType.Mobile2G,
            radioNetworkTypeFromCells(listOf(cdma), TelephonyManager.NETWORK_TYPE_1xRTT)
        )
    }

    @Test
    fun `empty readings report None`() {
        assertEquals(
            CellularNetworkType.None,
            radioNetworkTypeFromCells(emptyList(), TelephonyManager.NETWORK_TYPE_UNKNOWN)
        )
    }

    @Test
    fun `non EVDO CDMA network types report 2G`() {
        val networkTypes = listOf(
            TelephonyManager.NETWORK_TYPE_CDMA,
            TelephonyManager.NETWORK_TYPE_1xRTT,
            TelephonyManager.NETWORK_TYPE_IDEN,
        )

        for (networkType in networkTypes) {
            assertEquals(CellularNetworkType.Mobile2G, cellularNetworkTypeForCdma(networkType))
        }
    }
}
