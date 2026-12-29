package com.vision.kiosk

import com.vision.kiosk.util.TempLevel
import com.vision.kiosk.util.TempThresholds
import org.junit.Assert.assertEquals
import org.junit.Test

class TempThresholdsTest {

    @Test
    fun below65_isNormal() {
        assertEquals(TempLevel.NORMAL, TempThresholds.level(0.0))
        assertEquals(TempLevel.NORMAL, TempThresholds.level(46.5))
        assertEquals(TempLevel.NORMAL, TempThresholds.level(64.99))
    }

    @Test
    fun between65And79_isHigh() {
        assertEquals(TempLevel.HIGH, TempThresholds.level(65.0))
        assertEquals(TempLevel.HIGH, TempThresholds.level(72.3))
        assertEquals(TempLevel.HIGH, TempThresholds.level(79.99))
    }

    @Test
    fun atLeast80_isCritical() {
        assertEquals(TempLevel.CRITICAL, TempThresholds.level(80.0))
        assertEquals(TempLevel.CRITICAL, TempThresholds.level(95.0))
    }
}
