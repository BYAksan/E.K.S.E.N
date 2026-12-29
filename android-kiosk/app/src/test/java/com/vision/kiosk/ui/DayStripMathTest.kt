package com.vision.kiosk.ui

import com.vision.kiosk.model.VisionTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DayStripMathTest {
    @Test
    fun parsesOnlyClockTimes() {
        assertEquals(570, DayStripMath.parseMinutes("9:30"))
        assertEquals(870, DayStripMath.parseMinutes("14.30"))
        assertNull(DayStripMath.parseMinutes("yarın"))
        assertNull(DayStripMath.parseMinutes("25:00"))
        assertNull(DayStripMath.parseMinutes(null))
    }

    @Test
    fun picksNextOpenTask() {
        val tasks = listOf(
            DayStripMath.Task(1050, "Alışveriş", false),
            DayStripMath.Task(900, "Toplantı", false),
            DayStripMath.Task(880, "Bitmiş", true),
            DayStripMath.Task(570, "Geçmiş", false)
        )
        assertEquals("Toplantı", DayStripMath.next(tasks, 862)?.title)
        assertNull(DayStripMath.next(tasks, 1100))
        assertEquals("38 dk sonra", DayStripMath.remaining(38))
        assertEquals("2 sa 5 dk sonra", DayStripMath.remaining(125))
    }

    @Test
    fun legacyThemeKeys_fallBackToIvory() {
        assertEquals(VisionTheme.IVORY, VisionTheme.fromKey("auto"))
        assertEquals(VisionTheme.IVORY, VisionTheme.fromKey(null))
    }
}
