package com.vision.kiosk.ui.controllers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PcMediaRenderStateTest {

    @Test
    fun hiddenTab_defersStatePairingThemeAndClockUntilShown() {
        val state = PcMediaRenderState()
        assertFalse(state.isTabVisible)

        // Hidden tab events must not trigger immediate renders
        assertFalse(state.onStateUpdated())
        assertTrue(state.pendingRender)

        assertFalse(state.onPairingRefreshRequested())
        assertTrue(state.pendingPairingRefresh)

        assertFalse(state.onNightModeChanged(true))
        assertTrue(state.nightActive)
        assertTrue(state.pendingTheme)

        assertFalse(state.onNightClockUpdated("22:15"))
        assertEquals("22:15", state.lastNightClockText)
        assertNull(state.appliedNightClockText)

        // Newer minute while still hidden overwrites cached clock text without applying
        assertFalse(state.onNightClockUpdated("22:16"))
        assertEquals("22:16", state.lastNightClockText)
        assertNull(state.appliedNightClockText)

        // Showing tab flushes theme, latest clock text, and single renderAll pass
        val action = state.onTabShown()
        assertTrue(state.isTabVisible)
        assertTrue(action.applyTheme)
        assertEquals("22:16", action.nightClockTextToApply)
        assertTrue(action.renderAll)

        // All dirty flags are cleared after onTabShown()
        assertFalse(state.pendingRender)
        assertFalse(state.pendingTheme)
        assertFalse(state.pendingPairingRefresh)
        assertEquals("22:16", state.appliedNightClockText)
    }

    @Test
    fun pushStateThenOnTabShown_performsSingleRenderPass() {
        val state = PcMediaRenderState()

        // MainActivity.applyMode(PC_MEDIA) calls pushPcMediaState() then onTabShown()
        assertFalse(state.onStateUpdated())
        val firstShow = state.onTabShown()
        assertTrue(firstShow.renderAll)
        assertFalse(firstShow.applyTheme)

        // Repeated applyVisualState() with unchanged nightActive is a no-op
        assertFalse(state.onNightModeChanged(false))

        // If already visible and pushPcMediaState() runs before onTabShown(), no double render
        assertTrue(state.onStateUpdated())
        val redundantShow = state.onTabShown()
        assertFalse(redundantShow.applyTheme)
        assertNull(redundantShow.nightClockTextToApply)
        assertFalse(redundantShow.renderAll)
    }

    @Test
    fun visibleTab_updatesImmediatelyAndDeduplicatesNightClock() {
        val state = PcMediaRenderState()
        state.onTabShown()

        assertTrue(state.onStateUpdated())
        assertTrue(state.onPairingRefreshRequested())

        // First night clock update while visible applies
        assertTrue(state.onNightClockUpdated("09:30"))
        assertEquals("09:30", state.appliedNightClockText)

        // Identical minute text is skipped
        assertFalse(state.onNightClockUpdated("09:30"))

        // Next minute applies
        assertTrue(state.onNightClockUpdated("09:31"))
        assertEquals("09:31", state.appliedNightClockText)

        // Hide and re-show within the same minute does not re-apply identical clock text
        state.onTabHidden()
        assertFalse(state.isTabVisible)
        assertFalse(state.onNightClockUpdated("09:31"))

        val reshow = state.onTabShown()
        assertNull(reshow.nightClockTextToApply)
        // Re-showing from hidden still triggers one renderAll so artwork/progress tick resume
        assertTrue(reshow.renderAll)
    }

    @Test
    fun nightModeToggle_whileVisibleAppliesImmediatelyAndSkipsDuplicate() {
        val state = PcMediaRenderState()
        state.onTabShown()

        // Unchanged value does nothing
        assertFalse(state.onNightModeChanged(false))

        // Transition false -> true applies immediately
        assertTrue(state.onNightModeChanged(true))
        assertTrue(state.nightActive)
        assertFalse(state.pendingTheme)

        // Repeated true does nothing
        assertFalse(state.onNightModeChanged(true))

        // Transition true -> false while hidden defers until shown
        state.onTabHidden()
        assertFalse(state.onNightModeChanged(false))
        assertFalse(state.nightActive)
        assertTrue(state.pendingTheme)

        val action = state.onTabShown()
        assertTrue(action.applyTheme)
        assertTrue(action.renderAll)
        assertFalse(state.pendingTheme)
    }
}
