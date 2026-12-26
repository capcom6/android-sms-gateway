package me.capcom.smsgateway.modules.connection

import android.telephony.TelephonyManager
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
