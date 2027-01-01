package com.vision.kiosk.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FullscreenExitOverlayStateTest {

    @Test
    fun enterFullscreen_showsExitButtonAndSchedulesAutoHide() {
        val state = FullscreenExitOverlayState()
        assertFalse(state.isFullscreenActive)
        assertFalse(state.isExitButtonVisible)
        assertFalse(state.isAutoHideScheduled)

        val decision = state.onFullscreenEntered(touchExplorationEnabled = false)

        assertTrue(state.isFullscreenActive)
        assertTrue(state.isExitButtonVisible)
        assertTrue(state.isAutoHideScheduled)
        assertTrue(decision.buttonVisible)
        assertTrue(decision.cancelPendingAutoHide)
        assertEquals(FullscreenExitOverlayState.DEFAULT_AUTO_HIDE_DELAY_MS, decision.scheduleAutoHideDelayMs)
        assertEquals(1, state.scheduleGeneration)
    }

    @Test
    fun autoHideTimeout_hidesButtonWhenTouchExplorationDisabled() {
        val state = FullscreenExitOverlayState()
        state.onFullscreenEntered(touchExplorationEnabled = false)

        val decision = state.onAutoHideTimeout(touchExplorationEnabled = false)

        assertTrue(state.isFullscreenActive)
        assertFalse(state.isExitButtonVisible)
        assertFalse(state.isAutoHideScheduled)
        assertFalse(decision.buttonVisible)
        assertNull(decision.scheduleAutoHideDelayMs)
    }

    @Test
    fun userInteraction_reappearsButtonAndResetsAutoHideTimer() {
        val state = FullscreenExitOverlayState()
        state.onFullscreenEntered(touchExplorationEnabled = false)
        assertEquals(1, state.scheduleGeneration)

        // Tap while still visible resets the timer
        val whileVisible = state.onUserInteraction(touchExplorationEnabled = false)
        assertTrue(whileVisible.buttonVisible)
        assertTrue(whileVisible.cancelPendingAutoHide)
        assertEquals(FullscreenExitOverlayState.DEFAULT_AUTO_HIDE_DELAY_MS, whileVisible.scheduleAutoHideDelayMs)
        assertEquals(2, state.scheduleGeneration)

        // Timeout hides the button
        state.onAutoHideTimeout(touchExplorationEnabled = false)
        assertFalse(state.isExitButtonVisible)

        // Tap while hidden shows the button again and schedules a fresh timer
        val afterHidden = state.onUserInteraction(touchExplorationEnabled = false)
        assertTrue(state.isExitButtonVisible)
        assertTrue(state.isAutoHideScheduled)
        assertTrue(afterHidden.buttonVisible)
        assertTrue(afterHidden.cancelPendingAutoHide)
        assertEquals(FullscreenExitOverlayState.DEFAULT_AUTO_HIDE_DELAY_MS, afterHidden.scheduleAutoHideDelayMs)
        assertEquals(3, state.scheduleGeneration)
    }

    @Test
    fun touchExplorationEnabled_neverAutoHidesButton() {
        val state = FullscreenExitOverlayState()

        val enter = state.onFullscreenEntered(touchExplorationEnabled = true)
        assertTrue(state.isExitButtonVisible)
        assertFalse(state.isAutoHideScheduled)
        assertTrue(enter.buttonVisible)
        assertTrue(enter.cancelPendingAutoHide)
        assertNull(enter.scheduleAutoHideDelayMs)

        val tap = state.onUserInteraction(touchExplorationEnabled = true)
        assertTrue(state.isExitButtonVisible)
        assertFalse(state.isAutoHideScheduled)
        assertTrue(tap.buttonVisible)
        assertTrue(tap.cancelPendingAutoHide)
        assertNull(tap.scheduleAutoHideDelayMs)

        // Even if a stale timeout fires after TalkBack was enabled mid-session, keep button visible
        val staleTimeout = state.onAutoHideTimeout(touchExplorationEnabled = true)
        assertTrue(state.isExitButtonVisible)
        assertFalse(state.isAutoHideScheduled)
        assertTrue(staleTimeout.buttonVisible)
        assertNull(staleTimeout.scheduleAutoHideDelayMs)
    }

    @Test
    fun exitFullscreen_cancelsTimerClearsStateAndIgnoresSubsequentEvents() {
        val state = FullscreenExitOverlayState()
        state.onFullscreenEntered(touchExplorationEnabled = false)

        val exit = state.onFullscreenExited()
        assertFalse(state.isFullscreenActive)
        assertFalse(state.isExitButtonVisible)
        assertFalse(state.isAutoHideScheduled)
        assertFalse(exit.buttonVisible)
        assertTrue(exit.cancelPendingAutoHide)
        assertNull(exit.scheduleAutoHideDelayMs)

        val touchWhileInactive = state.onUserInteraction(touchExplorationEnabled = false)
        assertFalse(touchWhileInactive.buttonVisible)
        assertTrue(touchWhileInactive.cancelPendingAutoHide)
        assertNull(touchWhileInactive.scheduleAutoHideDelayMs)

        val timeoutWhileInactive = state.onAutoHideTimeout(touchExplorationEnabled = false)
        assertFalse(timeoutWhileInactive.buttonVisible)
        assertTrue(timeoutWhileInactive.cancelPendingAutoHide)
        assertNull(timeoutWhileInactive.scheduleAutoHideDelayMs)
    }
}
