package com.vision.kiosk.util

import com.vision.kiosk.model.BatteryPowerSnapshot
import com.vision.kiosk.model.BatteryPowerState
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pure-Kotlin battery & net-watt calibration math for Samsung/MediaTek tablets.
 * Constants match `android.os.BatteryManager` values so unit tests run on JVM without stubs.
 */
object BatteryPowerMath {
    const val STATUS_CHARGING = 2
    const val STATUS_DISCHARGING = 3
    const val STATUS_NOT_CHARGING = 4
    const val STATUS_FULL = 5

    const val PLUGGED_NONE = 0
    const val PLUGGED_AC = 1
    const val PLUGGED_USB = 2
    const val PLUGGED_WIRELESS = 4

    const val WARM_TEMP_THRESHOLD_C = 38.0
    const val DRAINING_WATT_THRESHOLD = -0.15
    const val CAP_ZERO_WATT_EPSILON = 0.08

    fun computeSnapshot(
        percent: Int,
        voltageMv: Int,
        rawCurrentNowUa: Long,
        rawCurrentAvgUa: Long = rawCurrentNowUa,
        tempTenthsC: Int,
        plugged: Int,
        status: Int
    ): BatteryPowerSnapshot {
        val safePercent = percent.coerceIn(0, 100)
        val safeVoltageMv = voltageMv.coerceAtLeast(0)
        val tempC = tempTenthsC / 10.0

        val signedNowUa = calibrateSignedCurrentUa(rawCurrentNowUa, safeVoltageMv, plugged, status)
        val signedAvgUa = calibrateSignedCurrentUa(rawCurrentAvgUa, safeVoltageMv, plugged, status)

        val currentNowMa = signedNowUa / 1000.0
        val currentAvgMa = signedAvgUa / 1000.0
        val netWatts = (safeVoltageMv / 1000.0) * (signedNowUa / 1_000_000.0)

        val isPlugged = plugged != PLUGGED_NONE
        val isAtProtectionCap = isPlugged &&
            safePercent in 79..86 &&
            (status == STATUS_FULL || status == STATUS_NOT_CHARGING)

        val state = when {
            tempC >= WARM_TEMP_THRESHOLD_C -> BatteryPowerState.WARM
            netWatts < DRAINING_WATT_THRESHOLD && !isAtProtectionCap -> BatteryPowerState.DRAINING
            isAtProtectionCap -> BatteryPowerState.CAP_STABLE
            isPlugged -> BatteryPowerState.CHARGING
            else -> BatteryPowerState.ON_BATTERY
        }

        val pluggedSource = when (plugged) {
            PLUGGED_AC -> "AC"
            PLUGGED_USB -> "USB"
            PLUGGED_WIRELESS -> "Kablosuz"
            else -> "Pil"
        }

        val statusLabel = when (state) {
            BatteryPowerState.WARM -> "Sıcak"
            BatteryPowerState.DRAINING -> "Deşarj"
            BatteryPowerState.CAP_STABLE -> "Koruma (%$safePercent)"
            BatteryPowerState.CHARGING -> "Şarj Oluyor"
            BatteryPowerState.ON_BATTERY -> "Pilde"
        }

        return BatteryPowerSnapshot(
            percent = safePercent,
            voltageMv = safeVoltageMv,
            currentNowMa = currentNowMa,
            currentAvgMa = currentAvgMa,
            netWatts = netWatts,
            tempC = tempC,
            pluggedSource = pluggedSource,
            statusLabel = statusLabel,
            state = state,
            isAtProtectionCap = isAtProtectionCap
        )
    }

    /**
     * Calibrates Samsung/MediaTek `CURRENT_NOW` sign against `EXTRA_STATUS` because
     * different OEM HALs report charging as either positive or negative microamperes.
     */
    fun calibrateSignedCurrentUa(
        rawCurrentUa: Long,
        voltageMv: Int,
        plugged: Int,
        status: Int
    ): Double {
        if (rawCurrentUa == 0L || rawCurrentUa == Long.MIN_VALUE || rawCurrentUa == Int.MIN_VALUE.toLong()) {
            return 0.0
        }
        val absUa = abs(rawCurrentUa.toDouble())
        return when {
            status == STATUS_CHARGING -> absUa
            status == STATUS_DISCHARGING -> -absUa
            plugged != PLUGGED_NONE && (status == STATUS_FULL || status == STATUS_NOT_CHARGING) -> {
                val rawWatts = (voltageMv / 1000.0) * (rawCurrentUa / 1_000_000.0)
                if (abs(rawWatts) < CAP_ZERO_WATT_EPSILON) 0.0 else rawCurrentUa.toDouble()
            }
            plugged == PLUGGED_NONE -> -absUa
            else -> rawCurrentUa.toDouble()
        }
    }

    /** Compact top-bar readout string for the Live Net Watt badge. */
    fun formatBadgeText(snapshot: BatteryPowerSnapshot): String = when (snapshot.state) {
        BatteryPowerState.CAP_STABLE -> "0.0W · %${snapshot.percent}"
        BatteryPowerState.WARM -> "${formatSignedWatts(snapshot.netWatts)} · ${snapshot.tempC.roundToInt()}°C"
        else -> formatSignedWatts(snapshot.netWatts)
    }

    fun formatSignedWatts(watts: Double): String {
        val cleaned = if (abs(watts) < 0.05) 0.0 else watts
        return if (cleaned > 0.0) {
            String.format(Locale.US, "+%.1fW", cleaned)
        } else {
            String.format(Locale.US, "%.1fW", cleaned)
        }
    }
}
