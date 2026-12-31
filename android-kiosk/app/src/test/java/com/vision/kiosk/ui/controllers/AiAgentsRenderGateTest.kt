package com.vision.kiosk.ui.controllers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AiAgentsRenderGateTest {

    @Test
    fun onAgentsChanged_rendersOnlyWhenTabVisibleAndDetailClosed() {
        assertFalse(AiAgentsRenderGate.shouldRenderOnAgentsChanged(isTabVisible = false, detailOpen = false))
        assertFalse(AiAgentsRenderGate.shouldRenderOnAgentsChanged(isTabVisible = false, detailOpen = true))
        assertFalse(AiAgentsRenderGate.shouldRenderOnAgentsChanged(isTabVisible = true, detailOpen = true))
        assertTrue(AiAgentsRenderGate.shouldRenderOnAgentsChanged(isTabVisible = true, detailOpen = false))
    }

    @Test
    fun paneTint_defersRenderWhenInactiveAndRendersWhenActive() {
        val state = AiAgentsPaneState()
        assertFalse(state.active)

        // Initial tint while hidden updates colors (changed = true) but defers render
        val hiddenTint = state.onTint(primaryColor = 0xFFFFFF, mutedColor = 0x888888)
        assertTrue(hiddenTint.changed)
        assertFalse(hiddenTint.shouldRender)
        assertEquals(0xFFFFFF, state.primary)
        assertEquals(0x888888, state.muted)

        // Identical tint is a no-op even after becoming active
        state.onStart()
        assertTrue(state.active)
        val sameTint = state.onTint(primaryColor = 0xFFFFFF, mutedColor = 0x888888)
        assertFalse(sameTint.changed)
        assertFalse(sameTint.shouldRender)

        // Night mode tint while active updates colors and triggers immediate render
        val nightTint = state.onTint(primaryColor = 0xFFBF69, mutedColor = 0x6B4C23)
        assertTrue(nightTint.changed)
        assertTrue(nightTint.shouldRender)
        assertEquals(0xFFBF69, state.primary)
        assertEquals(0x6B4C23, state.muted)

        // Stopping pane suppresses render on subsequent tint changes until start()
        state.onStop()
        assertFalse(state.active)
        val dayTintWhileHidden = state.onTint(primaryColor = 0xFFFFFF, mutedColor = 0x888888)
        assertTrue(dayTintWhileHidden.changed)
        assertFalse(dayTintWhileHidden.shouldRender)
    }
}
