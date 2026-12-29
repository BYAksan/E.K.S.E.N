package com.vision.kiosk.util

import com.vision.kiosk.model.BatteryPowerState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BatteryPowerMathTest {

    @Test
    fun charging_calibratesNegativeOemCurrentToPositiveWatts() {
        // MediaTek/Samsung HALs sometimes report negative microamperes while charging.
        val snap = BatteryPowerMath.computeSnapshot(
            percent = 52,
            voltageMv = 4000,
            rawCurrentNowUa = -600_000L,
            rawCurrentAvgUa = -550_000L,
            tempTenthsC = 310,
            plugged = BatteryPowerMath.PLUGGED_USB,
            status = BatteryPowerMath.STATUS_CHARGING
        )
        assertEquals(BatteryPowerState.CHARGING, snap.state)
        assertFalse(snap.isAtProtectionCap)
        assertEquals(2.4, snap.netWatts, 0.01)
        assertEquals(600.0, snap.currentNowMa, 0.01)
        assertEquals(550.0, snap.currentAvgMa, 0.01)
        assertEquals("+2.4W", BatteryPowerMath.formatBadgeText(snap))
    }

    @Test
    fun discharging_calibratesPositiveOemCurrentToNegativeWatts() {
        val snap = BatteryPowerMath.computeSnapshot(
            percent = 45,
            voltageMv = 3800,
            rawCurrentNowUa = 400_000L,
            tempTenthsC = 320,
            plugged = BatteryPowerMath.PLUGGED_USB,
            status = BatteryPowerMath.STATUS_DISCHARGING
        )
        assertEquals(BatteryPowerState.DRAINING, snap.state)
        assertEquals(-1.52, snap.netWatts, 0.01)
        assertEquals("-1.5W", BatteryPowerMath.formatBadgeText(snap))
    }

    @Test
    fun protectionCap80Percent_nearZeroClampsToCapStable() {
        val snap = BatteryPowerMath.computeSnapshot(
            percent = 80,
            voltageMv = 4150,
            rawCurrentNowUa = 12_000L, // ~0.05W < 0.08W epsilon
            tempTenthsC = 290,
            plugged = BatteryPowerMath.PLUGGED_USB,
            status = BatteryPowerMath.STATUS_NOT_CHARGING
        )
        assertTrue(snap.isAtProtectionCap)
        assertEquals(BatteryPowerState.CAP_STABLE, snap.state)
        assertEquals(0.0, snap.netWatts, 0.001)
        assertEquals("0.0W · %80", BatteryPowerMath.formatBadgeText(snap))
    }

    @Test
    fun warmTemp_overridesChargingAndDrainingPriority() {
        val snap = BatteryPowerMath.computeSnapshot(
            percent = 60,
            voltageMv = 4000,
            rawCurrentNowUa = -500_000L,
            tempTenthsC = 385,
            plugged = BatteryPowerMath.PLUGGED_USB,
            status = BatteryPowerMath.STATUS_DISCHARGING
        )
        assertEquals(BatteryPowerState.WARM, snap.state)
        assertEquals(38.5, snap.tempC, 0.01)
        assertEquals("-2.0W · 39°C", BatteryPowerMath.formatBadgeText(snap))
    }

    @Test
    fun onBattery_gentleDrainReportsOnBatteryWhenAboveThreshold() {
        val snap = BatteryPowerMath.computeSnapshot(
            percent = 70,
            voltageMv = 3900,
            rawCurrentNowUa = 20_000L, // -0.078W, not < -0.15W
            tempTenthsC = 270,
            plugged = BatteryPowerMath.PLUGGED_NONE,
            status = BatteryPowerMath.STATUS_DISCHARGING
        )
        assertEquals(BatteryPowerState.ON_BATTERY, snap.state)
        assertEquals("Pil", snap.pluggedSource)
    }

    @Test
    fun unsupportedCurrentSentinel_yieldsZero() {
        val snap = BatteryPowerMath.computeSnapshot(
            percent = 80,
            voltageMv = 4100,
            rawCurrentNowUa = Long.MIN_VALUE,
            tempTenthsC = 300,
            plugged = BatteryPowerMath.PLUGGED_AC,
            status = BatteryPowerMath.STATUS_FULL
        )
        assertEquals(0.0, snap.netWatts, 0.001)
        assertEquals(BatteryPowerState.CAP_STABLE, snap.state)
    }
}
