package me.capcom.smsgateway.modules.health.monitors

import android.content.Context
import android.os.Build
import android.telephony.TelephonyManager
import me.capcom.smsgateway.modules.health.domain.CheckResult
import me.capcom.smsgateway.modules.health.domain.Status

class SignalMonitor(
    private val context: Context
) {
    fun healthCheck(): Map<String, CheckResult> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return emptyMap()

        val telephonyManager =
            context.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
        val signalStrength = try {
            telephonyManager.signalStrength
        } catch (e: SecurityException) {
            null
        } ?: return emptyMap()

        val checks = mutableMapOf(
            "level" to CheckResult(
                if (signalStrength.level.toLong() > 0) Status.PASS else Status.FAIL,
                signalStrength.level.toLong(),
                "level",
                "Cellular signal level, from 0 (none) to 4 (full)"
            )
        )

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            selectStrongestCell(signalStrength.cellSignalStrengths) { it.level }?.let { cell ->
                checks["level"] = CheckResult(
                    if (cell.level.toLong() > 0) Status.PASS else Status.FAIL,
                    cell.level.toLong(),
                    "level",
                    "Cellular signal level, from 0 (none) to 4 (full)"
                )

                cell.dbm
                    .takeIf { it != Int.MAX_VALUE }
                    ?.let { dbm ->
                        checks["dbm"] = CheckResult(
                            Status.PASS,
                            dbm.toLong(),
                            "dBm",
                            "Cellular signal strength"
                        )
                    }
            }
        }

        return checks
    }
}

internal fun <T> selectStrongestCell(
    cellSignalStrengths: List<T>,
    levelOf: (T) -> Int,
): T? = cellSignalStrengths.maxByOrNull(levelOf)
