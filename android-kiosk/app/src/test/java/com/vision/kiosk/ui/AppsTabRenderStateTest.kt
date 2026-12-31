package com.vision.kiosk.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppsTabRenderStateTest {

    @Test
    fun hiddenTab_defersRebuildUntilShownAndClearsDirtyFlag() {
        val state = AppsCardRenderState()
        assertFalse(state.isTabVisible)
        assertTrue(state.cardsDirty)

        // Updates while hidden must not trigger immediate rebuild
        assertFalse(state.requestRebuild())
        assertTrue(state.cardsDirty)

        // Showing tab triggers rebuild once
        assertTrue(state.onTabShown(gridCols = 4, configChanged = false))
        assertTrue(state.isTabVisible)
        state.onCardsRebuilt(gridCols = 4)
        assertFalse(state.cardsDirty)

        // Hiding and re-showing without changes or config diff skips rebuild
        state.onTabHidden()
        assertFalse(state.isTabVisible)
        assertFalse(state.onTabShown(gridCols = 4, configChanged = false))

        // Data change while hidden marks dirty again
        state.onTabHidden()
        assertFalse(state.requestRebuild())
        assertTrue(state.cardsDirty)
        assertTrue(state.onTabShown(gridCols = 4, configChanged = false))
        state.onCardsRebuilt(gridCols = 4)
        assertFalse(state.cardsDirty)
    }

    @Test
    fun visibleTab_rebuildsImmediatelyAndRespondsToConfigOrColumnChanges() {
        val state = AppsCardRenderState()
        assertTrue(state.onTabShown(gridCols = 4, configChanged = false))
        state.onCardsRebuilt(gridCols = 4)

        // While visible, requestRebuild returns true immediately
        assertTrue(state.requestRebuild())
        state.onCardsRebuilt(gridCols = 4)

        // Grid column change on tab shown forces rebuild even if cardsDirty is false
        state.onTabHidden()
        assertFalse(state.cardsDirty)
        assertTrue(state.onTabShown(gridCols = 5, configChanged = false))
        state.onCardsRebuilt(gridCols = 5)

        // Config change (host/custom shortcuts) forces rebuild even if cardsDirty is false
        state.onTabHidden()
        assertTrue(state.onTabShown(gridCols = 5, configChanged = true))
        state.onCardsRebuilt(gridCols = 5)
        assertFalse(state.cardsDirty)
    }

    @Test
    fun packageInstallCache_cachesLookupsUntilInvalidated() {
        val installed = mutableSetOf("org.jellyfin.mobile")
        var lookupCount = 0
        val cache = PackageInstallCache { pkg ->
            lookupCount++
            pkg in installed
        }

        // First query hits lookup
        assertTrue(cache.isInstalled("org.jellyfin.mobile"))
        assertFalse(cache.isInstalled("org.schabi.newpipe"))
        assertEquals(2, lookupCount)
        assertEquals(2, cache.size())

        // Repeated queries hit in-memory cache (0 additional lookups)
        assertTrue(cache.isInstalled("org.jellyfin.mobile"))
        assertFalse(cache.isInstalled("org.schabi.newpipe"))
        assertEquals(2, lookupCount)

        // Blank package names never trigger lookup
        assertFalse(cache.isInstalled(""))
        assertFalse(cache.isInstalled("   "))
        assertEquals(2, lookupCount)

        // Simulate app install + full cache invalidation (onResume / broadcast)
        installed.add("org.schabi.newpipe")
        cache.invalidate()
        assertEquals(0, cache.size())
        assertTrue(cache.isInstalled("org.schabi.newpipe"))
        assertEquals(3, lookupCount)

        // Single package invalidation only re-queries that package
        installed.remove("org.schabi.newpipe")
        cache.invalidatePackage("org.schabi.newpipe")
        assertFalse(cache.isInstalled("org.schabi.newpipe"))
        assertEquals(4, lookupCount)
    }
}
