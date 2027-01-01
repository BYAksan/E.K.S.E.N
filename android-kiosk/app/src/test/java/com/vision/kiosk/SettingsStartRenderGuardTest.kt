package com.vision.kiosk

import com.vision.kiosk.model.VisionTheme
import com.vision.kiosk.ui.MirrorScene
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsStartRenderGuardTest {

    @Test
    fun initialLaunch_skipsDuplicateOnStartRender_andRefreshesAfterOnStop() {
        val guard = SettingsStartRenderGuard()
        var renderCount = 0

        // onCreate renders once
        renderCount++
        guard.onCreateRendered()

        // Immediately following onStart skips duplicate render
        if (guard.shouldRenderOnStart()) renderCount++
        assertEquals(1, renderCount)

        // Repeated check without onStop still does not render
        assertFalse(guard.shouldRenderOnStart())

        // Leaving and returning (onStop -> onStart) refreshes once
        guard.onStop()
        assertTrue(guard.shouldRenderOnStart())
        renderCount++
        assertEquals(2, renderCount)
        assertFalse(guard.shouldRenderOnStart())

        // Second background -> foreground cycle also refreshes
        guard.onStop()
        assertTrue(guard.shouldRenderOnStart())
        renderCount++
        assertEquals(3, renderCount)
    }

    @Test
    fun launchAndReopen_rasterizesElevenPreviewsOnceThenZeroFromCache() {
        val scenicThemes = VisionTheme.entries.filter { MirrorScene.has(it) }
        assertEquals(11, scenicThemes.size)

        val simulatedCache = mutableSetOf<String>()
        var rasterizations = 0
        fun renderAppearanceOnce(dayKey: String) {
            for (theme in scenicThemes) {
                val key = MirrorScene.previewCacheKey(theme, 402, 240) { dayKey }
                if (simulatedCache.add(key)) rasterizations++
            }
        }

        // First launch: onCreate renders once, onStart skipped by guard -> 11 rasterizations (down from 22)
        val firstLaunchGuard = SettingsStartRenderGuard()
        renderAppearanceOnce("20261231")
        firstLaunchGuard.onCreateRendered()
        if (firstLaunchGuard.shouldRenderOnStart()) renderAppearanceOnce("20261231")
        assertEquals(11, rasterizations)

        // Returning from background (onStop -> onStart) hits cache -> 0 new rasterizations
        firstLaunchGuard.onStop()
        assertTrue(firstLaunchGuard.shouldRenderOnStart())
        renderAppearanceOnce("20261231")
        assertEquals(11, rasterizations)

        // Reopening SettingsActivity later on same day hits cache -> 0 new rasterizations
        val reopenGuard = SettingsStartRenderGuard()
        renderAppearanceOnce("20261231")
        reopenGuard.onCreateRendered()
        if (reopenGuard.shouldRenderOnStart()) renderAppearanceOnce("20261231")
        assertEquals(11, rasterizations)

        // Next day: only POSTER invalidates and re-rasterizes (+1)
        renderAppearanceOnce("20270101")
        assertEquals(12, rasterizations)
    }
}
