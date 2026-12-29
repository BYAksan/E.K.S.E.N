package com.vision.kiosk

import com.vision.kiosk.util.NightModeHelper
import com.vision.kiosk.util.NightModeHelper.ManualOverride
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NightModeHelperTest {

    // ---------- isTimeInWindow: standart aralık 02:00 (120) - 08:00 (480) ----------

    @Test
    fun standardWindow_boundaries() {
        // 01:59 -> dışı, 02:00 -> tam sınır (dahil), 07:59 -> içi, 08:00 -> dışı
        assertFalse(NightModeHelper.isTimeInWindow(119, 120, 480))
        assertTrue(NightModeHelper.isTimeInWindow(120, 120, 480))
        assertTrue(NightModeHelper.isTimeInWindow(300, 120, 480))
        assertTrue(NightModeHelper.isTimeInWindow(479, 120, 480))
        assertFalse(NightModeHelper.isTimeInWindow(480, 120, 480))
        assertFalse(NightModeHelper.isTimeInWindow(0, 120, 480))
        assertFalse(NightModeHelper.isTimeInWindow(1439, 120, 480))
    }

    // ---------- Gece yarısını aşan aralık 23:00 (1380) - 06:00 (360) ----------

    @Test
    fun overnightWindow_boundaries() {
        assertFalse(NightModeHelper.isTimeInWindow(1379, 1380, 360)) // 22:59
        assertTrue(NightModeHelper.isTimeInWindow(1380, 1380, 360))  // 23:00
        assertTrue(NightModeHelper.isTimeInWindow(1439, 1380, 360))  // 23:59
        assertTrue(NightModeHelper.isTimeInWindow(0, 1380, 360))     // 00:00
        assertTrue(NightModeHelper.isTimeInWindow(30, 1380, 360))    // 00:30
        assertTrue(NightModeHelper.isTimeInWindow(359, 1380, 360))   // 05:59
        assertFalse(NightModeHelper.isTimeInWindow(360, 1380, 360))  // 06:00
        assertFalse(NightModeHelper.isTimeInWindow(720, 1380, 360))  // 12:00
    }

    @Test
    fun startEqualsEnd_alwaysFalse() {
        for (now in listOf(0, 120, 480, 720, 1439)) {
            assertFalse(NightModeHelper.isTimeInWindow(now, 300, 300))
        }
    }

    // ---------- evaluate ----------

    @Test
    fun evaluate_noneOverride_usesSchedule() {
        val inside = NightModeHelper.evaluate(true, 120, 480, 300, ManualOverride.NONE)
        assertTrue(inside.isActive)
        assertTrue(inside.inScheduleWindow)

        val outside = NightModeHelper.evaluate(true, 120, 480, 600, ManualOverride.NONE)
        assertFalse(outside.isActive)
        assertFalse(outside.inScheduleWindow)

        val scheduleDisabled = NightModeHelper.evaluate(false, 120, 480, 300, ManualOverride.NONE)
        assertFalse("Program kapalıyken pencere içinde bile aktif olmamalı", scheduleDisabled.isActive)
        assertTrue(scheduleDisabled.inScheduleWindow)
    }

    @Test
    fun evaluate_forceOn_overridesEverything() {
        val state = NightModeHelper.evaluate(false, 120, 480, 600, ManualOverride.FORCE_ON)
        assertTrue(state.isActive)
        assertFalse(state.inScheduleWindow)
        assertEquals(ManualOverride.FORCE_ON, state.manualOverride)
    }

    @Test
    fun evaluate_forceOff_overridesWindow() {
        val state = NightModeHelper.evaluate(true, 120, 480, 300, ManualOverride.FORCE_OFF)
        assertFalse(state.isActive)
        assertTrue(state.inScheduleWindow)
    }

    // ---------- toggleManual ----------

    @Test
    fun toggleManual_activeInsideWindow_becomesForceOff() {
        val current = NightModeHelper.evaluate(true, 120, 480, 300, ManualOverride.NONE)
        assertTrue(current.isActive)
        assertEquals(ManualOverride.FORCE_OFF, NightModeHelper.toggleManual(current))
    }

    @Test
    fun toggleManual_activeOutsideWindow_becomesNone() {
        val current = NightModeHelper.evaluate(true, 120, 480, 600, ManualOverride.FORCE_ON)
        assertTrue(current.isActive)
        assertFalse(current.inScheduleWindow)
        assertEquals(ManualOverride.NONE, NightModeHelper.toggleManual(current))
    }

    @Test
    fun toggleManual_inactiveInsideWindow_becomesNone() {
        val current = NightModeHelper.evaluate(true, 120, 480, 300, ManualOverride.FORCE_OFF)
        assertFalse(current.isActive)
        assertTrue(current.inScheduleWindow)
        assertEquals(ManualOverride.NONE, NightModeHelper.toggleManual(current))
    }

    @Test
    fun toggleManual_inactiveOutsideWindow_becomesForceOn() {
        val current = NightModeHelper.evaluate(true, 120, 480, 600, ManualOverride.NONE)
        assertFalse(current.isActive)
        assertFalse(current.inScheduleWindow)
        assertEquals(ManualOverride.FORCE_ON, NightModeHelper.toggleManual(current))
    }

    // ---------- reconcileOverrideOnWindowTransition ----------

    @Test
    fun reconcile_enteringWindow_clearsForceOn() {
        assertEquals(
            ManualOverride.NONE,
            NightModeHelper.reconcileOverrideOnWindowTransition(false, true, ManualOverride.FORCE_ON)
        )
    }

    @Test
    fun reconcile_leavingWindow_clearsForceOff() {
        assertEquals(
            ManualOverride.NONE,
            NightModeHelper.reconcileOverrideOnWindowTransition(true, false, ManualOverride.FORCE_OFF)
        )
    }

    @Test
    fun reconcile_otherTransitions_keepOverride() {
        // pencereye girerken FORCE_OFF temizlenmez
        assertEquals(
            ManualOverride.FORCE_OFF,
            NightModeHelper.reconcileOverrideOnWindowTransition(false, true, ManualOverride.FORCE_OFF)
        )
        // pencereden çıkarken FORCE_ON temizlenmez
        assertEquals(
            ManualOverride.FORCE_ON,
            NightModeHelper.reconcileOverrideOnWindowTransition(true, false, ManualOverride.FORCE_ON)
        )
        // pencere içinde kalındı
        assertEquals(
            ManualOverride.FORCE_OFF,
            NightModeHelper.reconcileOverrideOnWindowTransition(true, true, ManualOverride.FORCE_OFF)
        )
        assertEquals(
            ManualOverride.NONE,
            NightModeHelper.reconcileOverrideOnWindowTransition(false, false, ManualOverride.NONE)
        )
    }

    // ---------- formatMinutes ----------

    @Test
    fun formatMinutes_formatsHHmm() {
        assertEquals("00:00", NightModeHelper.formatMinutes(0))
        assertEquals("02:00", NightModeHelper.formatMinutes(120))
        assertEquals("08:00", NightModeHelper.formatMinutes(480))
        assertEquals("23:00", NightModeHelper.formatMinutes(1380))
        assertEquals("23:59", NightModeHelper.formatMinutes(1439))
        assertEquals("09:05", NightModeHelper.formatMinutes(545))
    }
}
