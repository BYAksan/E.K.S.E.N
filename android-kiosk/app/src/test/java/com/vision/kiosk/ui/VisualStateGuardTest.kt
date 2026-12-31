package com.vision.kiosk.ui

import android.view.WindowManager
import com.vision.kiosk.MainActivity
import com.vision.kiosk.model.ScreenMode
import com.vision.kiosk.model.VisionTheme
import com.vision.kiosk.util.NightModeHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VisualStateGuardTest {

    @Test
    fun firstApplication_alwaysAppliesBrightnessAndVisualState() {
        val guard = MainActivity.VisualStateGuard()

        // Even when nightActive didn't flip yet (false -> false), initial null state must trigger apply.
        assertTrue(guard.shouldTriggerOnNightModeEvaluated(prevNightActive = false, nextNightActive = false))

        val brightness = MainActivity.VisualStateGuard.computeScreenBrightness(
            nightActive = false,
            ecoActive = false,
            currentMode = ScreenMode.MAGIC_MIRROR,
            appsNightDimBypassed = false
        )
        assertEquals(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE, brightness, 0.0001f)
        assertTrue(guard.shouldApplyBrightness(brightness))

        val snapshot = MainActivity.VisualStateSnapshot(
            nightActive = false,
            ecoActive = false,
            themeKey = VisionTheme.EMBER.key
        )
        assertTrue(guard.shouldApplyVisualState(snapshot))
    }

    @Test
    fun unchangedMinuteTicksAndTabSwitches_skipBrightnessAndVisualState() {
        val guard = MainActivity.VisualStateGuard()
        val snapshot = MainActivity.VisualStateSnapshot(
            nightActive = false,
            ecoActive = false,
            themeKey = VisionTheme.EMBER.key
        )
        val dayBrightness = MainActivity.VisualStateGuard.computeScreenBrightness(
            nightActive = false,
            ecoActive = false,
            currentMode = ScreenMode.MAGIC_MIRROR,
            appsNightDimBypassed = false
        )

        assertTrue(guard.shouldApplyBrightness(dayBrightness))
        assertTrue(guard.shouldApplyVisualState(snapshot))

        // Consecutive minute ticks with unchanged nightActive do not trigger applyVisualState.
        assertFalse(guard.shouldTriggerOnNightModeEvaluated(prevNightActive = false, nextNightActive = false))
        assertFalse(guard.shouldApplyBrightness(dayBrightness))
        assertFalse(guard.shouldApplyVisualState(snapshot.copy()))

        // Switching across tabs with unchanged night/eco/theme skips both brightness and theme refresh.
        for (mode in ScreenMode.entries) {
            val nextBrightness = MainActivity.VisualStateGuard.computeScreenBrightness(
                nightActive = false,
                ecoActive = false,
                currentMode = mode,
                appsNightDimBypassed = false
            )
            assertFalse(guard.shouldApplyBrightness(nextBrightness))
            assertFalse(guard.shouldApplyVisualState(snapshot.copy()))
        }
    }

    @Test
    fun nightAppsWebViewBypass_updatesOnlyBrightnessWithoutReapplyingVisualTheme() {
        val guard = MainActivity.VisualStateGuard()
        val nightSnapshot = MainActivity.VisualStateSnapshot(
            nightActive = true,
            ecoActive = false,
            themeKey = VisionTheme.EMBER.key
        )

        // Initial night mode on AI tab -> applies NIGHT_BRIGHTNESS + visual state.
        val nightBrightness = MainActivity.VisualStateGuard.computeScreenBrightness(
            nightActive = true,
            ecoActive = false,
            currentMode = ScreenMode.AI,
            appsNightDimBypassed = true
        )
        assertEquals(NightModeHelper.NIGHT_BRIGHTNESS, nightBrightness, 0.0001f)
        assertTrue(guard.shouldApplyBrightness(nightBrightness))
        assertTrue(guard.shouldApplyVisualState(nightSnapshot))

        // Entering APPS tab while WebView night dim bypass is active -> restores brightness only.
        val bypassBrightness = MainActivity.VisualStateGuard.computeScreenBrightness(
            nightActive = true,
            ecoActive = false,
            currentMode = ScreenMode.APPS,
            appsNightDimBypassed = true
        )
        assertEquals(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE, bypassBrightness, 0.0001f)
        assertTrue(guard.shouldApplyBrightness(bypassBrightness))
        assertFalse(guard.shouldApplyVisualState(nightSnapshot))

        // Leaving APPS tab to INFO_PANEL -> returns to NIGHT_BRIGHTNESS without reapplying tab themes.
        val restoredNightBrightness = MainActivity.VisualStateGuard.computeScreenBrightness(
            nightActive = true,
            ecoActive = false,
            currentMode = ScreenMode.INFO_PANEL,
            appsNightDimBypassed = true
        )
        assertEquals(NightModeHelper.NIGHT_BRIGHTNESS, restoredNightBrightness, 0.0001f)
        assertTrue(guard.shouldApplyBrightness(restoredNightBrightness))
        assertFalse(guard.shouldApplyVisualState(nightSnapshot))
    }

    @Test
    fun realNightEcoAndThemeTransitions_triggerReapplyAndForceOverridesGuard() {
        val guard = MainActivity.VisualStateGuard()
        val day = MainActivity.VisualStateSnapshot(false, false, VisionTheme.MOON.key)
        val eco = MainActivity.VisualStateSnapshot(false, true, VisionTheme.MOON.key)
        val night = MainActivity.VisualStateSnapshot(true, false, VisionTheme.MOON.key)
        val otherTheme = MainActivity.VisualStateSnapshot(true, false, VisionTheme.POSTER.key)

        assertTrue(guard.shouldApplyVisualState(day))
        assertTrue(guard.shouldApplyBrightness(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE))

        // Day -> Eco
        val ecoBrightness = MainActivity.VisualStateGuard.computeScreenBrightness(
            nightActive = false,
            ecoActive = true,
            currentMode = ScreenMode.MAGIC_MIRROR,
            appsNightDimBypassed = false
        )
        assertEquals(NightModeHelper.ECO_BRIGHTNESS, ecoBrightness, 0.0001f)
        assertTrue(guard.shouldApplyBrightness(ecoBrightness))
        assertTrue(guard.shouldApplyVisualState(eco))

        // Eco -> Night
        assertTrue(guard.shouldTriggerOnNightModeEvaluated(prevNightActive = false, nextNightActive = true))
        val nightBrightness = MainActivity.VisualStateGuard.computeScreenBrightness(
            nightActive = true,
            ecoActive = false,
            currentMode = ScreenMode.MAGIC_MIRROR,
            appsNightDimBypassed = false
        )
        assertEquals(NightModeHelper.NIGHT_BRIGHTNESS, nightBrightness, 0.0001f)
        assertTrue(guard.shouldApplyBrightness(nightBrightness))
        assertTrue(guard.shouldApplyVisualState(night))

        // Night -> different theme key
        assertTrue(guard.shouldApplyVisualState(otherTheme))
        assertFalse(guard.shouldApplyVisualState(otherTheme))

        // Explicit force = true bypasses guard
        assertTrue(guard.shouldApplyVisualState(otherTheme, force = true))
        assertTrue(guard.shouldApplyBrightness(nightBrightness, force = true))
    }

    @Test
    fun mirrorSceneApplyGuard_skipsIdenticalAndRefreshesOnDayOrConfigOrTargetChange() {
        val guard = MirrorScene.ApplyGuard()
        val viewRoot = Any()
        val baseKey = MirrorScene.AppliedKey(
            theme = VisionTheme.POSTER,
            night = false,
            widthPixels = 1340,
            heightPixels = 800,
            today = "20261231",
            clockTextSize = 180f
        )

        // First apply runs
        assertTrue(guard.shouldApply(viewRoot, baseKey))
        // Repeated call with identical key skips
        assertFalse(guard.shouldApply(viewRoot, baseKey.copy()))

        // Midnight rollover refreshes POSTER and scene bitmaps
        val nextDayKey = baseKey.copy(today = "20270101")
        assertTrue(guard.shouldApply(viewRoot, nextDayKey))
        assertFalse(guard.shouldApply(viewRoot, nextDayKey.copy()))

        // Night toggle refreshes
        val nightKey = nextDayKey.copy(night = true)
        assertTrue(guard.shouldApply(viewRoot, nightKey))

        // Theme, dimensions, or clockTextSize changes refresh
        assertTrue(guard.shouldApply(viewRoot, nightKey.copy(theme = VisionTheme.EMBER)))
        assertTrue(guard.shouldApply(viewRoot, nightKey.copy(theme = VisionTheme.EMBER, widthPixels = 800, heightPixels = 1340)))
        assertTrue(guard.shouldApply(viewRoot, nightKey.copy(theme = VisionTheme.EMBER, widthPixels = 800, heightPixels = 1340, clockTextSize = 150f)))

        // Recreated Activity creates a new viewRoot -> must apply even with identical key
        val recreatedRoot = Any()
        val currentKey = nightKey.copy(theme = VisionTheme.EMBER, widthPixels = 800, heightPixels = 1340, clockTextSize = 150f)
        assertFalse(guard.shouldApply(viewRoot, currentKey))
        assertTrue(guard.shouldApply(recreatedRoot, currentKey))
        assertFalse(guard.shouldApply(recreatedRoot, currentKey))
    }
}
