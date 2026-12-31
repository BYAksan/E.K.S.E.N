package com.vision.kiosk.ui.controllers

import com.vision.kiosk.ui.MetricGaugeMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class MonitorControllerCacheTest {

    @Test
    fun renderState_skipsApplyColorsWhenNightAndKeysStableAndReappliesOnNightOrRowChange() {
        val state = MonitorController.RenderState()
        val keys = listOf("server", "pc-1", "pc-2")

        // Initial render inflates rows and applies colors
        val first = state.plan(keys, night = false)
        assertTrue(first.rowsChanged)
        assertTrue(first.shouldApplyColors)

        // 500 steady renders with same keys and night mode must never re-apply colors
        var colorApplyCount = 0
        repeat(500) {
            val next = state.plan(keys, night = false)
            assertFalse(next.rowsChanged)
            if (next.shouldApplyColors) colorApplyCount++
        }
        assertEquals(0, colorApplyCount)

        // Toggling night mode triggers applyColors without re-inflating rows
        val toNight = state.plan(keys, night = true)
        assertFalse(toNight.rowsChanged)
        assertTrue(toNight.shouldApplyColors)

        // Steady night renders skip applyColors again
        val steadyNight = state.plan(keys, night = true)
        assertFalse(steadyNight.rowsChanged)
        assertFalse(steadyNight.shouldApplyColors)

        // Adding a PC inflates rows and applies colors even with unchanged night mode
        val addedRow = state.plan(keys + "pc-3", night = true)
        assertTrue(addedRow.rowsChanged)
        assertTrue(addedRow.shouldApplyColors)
    }

    @Test
    fun alertBadgeCache_skipsUnchangedBadgeAndReusesDrawablesByColor() {
        val cache = MonitorController.AlertBadgeCache<Any>()
        var allocations = 0
        val factory: (Int) -> Any = { color ->
            allocations++
            "drawable-$color-$allocations"
        }

        val dayWarn = 0xFFCC8800.toInt()
        val dayDanger = 0xFFCC2222.toInt()
        val nightAmber = 0xFFFFB000.toInt()

        var badgeTag: Any? = null
        var badgeDrawable: Any? = null

        fun apply(level: MetricGaugeMath.GaugeLevel, fg: Int): Boolean {
            val next = MonitorController.BadgeState(level, fg)
            if (!cache.shouldUpdate(badgeTag, next)) return false
            badgeTag = next
            badgeDrawable = if (level == MetricGaugeMath.GaugeLevel.NORMAL) {
                null
            } else {
                cache.getOrCreateDrawable(fg, factory)
            }
            return true
        }

        // First WARNING applies and allocates 1 drawable
        assertTrue(apply(MetricGaugeMath.GaugeLevel.WARNING, dayWarn))
        assertEquals(1, allocations)
        val warnDrawable = badgeDrawable

        // 500 repeated WARNING renders with same color do not update or allocate
        repeat(500) {
            assertFalse(apply(MetricGaugeMath.GaugeLevel.WARNING, dayWarn))
        }
        assertEquals(1, allocations)
        assertSame(warnDrawable, badgeDrawable)

        // Switching to night mode changes fg -> updates badge and allocates 1 night drawable
        assertTrue(apply(MetricGaugeMath.GaugeLevel.WARNING, nightAmber))
        assertEquals(2, allocations)

        // Switching back to day mode reuses previously cached dayWarn drawable (0 new allocations)
        assertTrue(apply(MetricGaugeMath.GaugeLevel.WARNING, dayWarn))
        assertEquals(2, allocations)
        assertSame(warnDrawable, badgeDrawable)

        // Transitioning to CRITICAL allocates 1 danger drawable; NORMAL clears once then skips
        assertTrue(apply(MetricGaugeMath.GaugeLevel.CRITICAL, dayDanger))
        assertEquals(3, allocations)
        assertTrue(apply(MetricGaugeMath.GaugeLevel.NORMAL, 0))
        assertNull(badgeDrawable)
        assertFalse(apply(MetricGaugeMath.GaugeLevel.NORMAL, 0))
        assertEquals(3, allocations)
    }

    @Test
    fun batteryLevel_flagsLowUnpluggedBatteryAsCriticalInSinglePass() {
        assertEquals(MetricGaugeMath.GaugeLevel.CRITICAL, MonitorController.batteryLevel(15, charging = false))
        assertEquals(MetricGaugeMath.GaugeLevel.CRITICAL, MonitorController.batteryLevel(5, charging = false))
        assertNull(MonitorController.batteryLevel(15, charging = true))
        assertNull(MonitorController.batteryLevel(16, charging = false))
        assertNull(MonitorController.batteryLevel(null, charging = false))
    }
}
