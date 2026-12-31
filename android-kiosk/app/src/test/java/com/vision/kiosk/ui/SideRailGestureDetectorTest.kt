package com.vision.kiosk.ui

import com.vision.kiosk.ui.SideRailGestureDetector.Companion.ACTION_CANCEL
import com.vision.kiosk.ui.SideRailGestureDetector.Companion.ACTION_DOWN
import com.vision.kiosk.ui.SideRailGestureDetector.Companion.ACTION_MOVE
import com.vision.kiosk.ui.SideRailGestureDetector.Companion.ACTION_POINTER_DOWN
import com.vision.kiosk.ui.SideRailGestureDetector.Companion.ACTION_UP
import com.vision.kiosk.ui.SideRailGestureDetector.Result
import org.junit.Assert.assertEquals
import org.junit.Test

class SideRailGestureDetectorTest {

    private fun detector(): SideRailGestureDetector =
        SideRailGestureDetector.create(density = 2f, touchSlopPx = 16f)

    @Test
    fun leftEdgeSwipeRightTriggersOpenAndConsumesRemainder() {
        val d = detector() // edgeZone=48px, trigger=48px, cancelY=32px

        // Down inside 24dp edge zone passes through initially
        assertEquals(Result.PASS_THROUGH, d.onTouchEvent(ACTION_DOWN, 12f, 300f, railOpen = false))
        // Small movement below threshold still passes through
        assertEquals(Result.PASS_THROUGH, d.onTouchEvent(ACTION_MOVE, 36f, 304f, railOpen = false))
        // Crossing 24dp horizontally triggers rail open
        assertEquals(Result.TRIGGER_OPEN, d.onTouchEvent(ACTION_MOVE, 64f, 306f, railOpen = false))
        // Remaining move and up events of this swipe are consumed so content never sees them
        assertEquals(Result.CONSUME, d.onTouchEvent(ACTION_MOVE, 110f, 308f, railOpen = false))
        assertEquals(Result.CONSUME, d.onTouchEvent(ACTION_UP, 120f, 308f, railOpen = false))
    }

    @Test
    fun tapInsideEdgeZoneDoesNotTriggerOrConsume() {
        val d = detector()

        assertEquals(Result.PASS_THROUGH, d.onTouchEvent(ACTION_DOWN, 20f, 200f, railOpen = false))
        assertEquals(Result.PASS_THROUGH, d.onTouchEvent(ACTION_MOVE, 24f, 202f, railOpen = false))
        assertEquals(Result.PASS_THROUGH, d.onTouchEvent(ACTION_UP, 24f, 202f, railOpen = false))
    }

    @Test
    fun touchOutside24dpEdgeZoneNeverTriggers() {
        val d = detector() // edgeZone=48px (24dp)

        // Touch inside old 88dp strip (e.g. 40dp = 80px) must pass straight through to content
        assertEquals(Result.PASS_THROUGH, d.onTouchEvent(ACTION_DOWN, 80f, 300f, railOpen = false))
        assertEquals(Result.PASS_THROUGH, d.onTouchEvent(ACTION_MOVE, 200f, 300f, railOpen = false))
        assertEquals(Result.PASS_THROUGH, d.onTouchEvent(ACTION_UP, 220f, 300f, railOpen = false))
    }

    @Test
    fun verticalScrollNearLeftEdgeCancelsTracking() {
        val d = detector()

        assertEquals(Result.PASS_THROUGH, d.onTouchEvent(ACTION_DOWN, 10f, 300f, railOpen = false))
        // Vertical drag exceeds cancelY and dominates dx
        assertEquals(Result.PASS_THROUGH, d.onTouchEvent(ACTION_MOVE, 16f, 350f, railOpen = false))
        // Subsequent horizontal drift should not trigger after vertical scroll took over
        assertEquals(Result.PASS_THROUGH, d.onTouchEvent(ACTION_MOVE, 90f, 360f, railOpen = false))
        assertEquals(Result.PASS_THROUGH, d.onTouchEvent(ACTION_UP, 90f, 360f, railOpen = false))
    }

    @Test
    fun multiTouchCancelsTrackingBeforeTrigger() {
        val d = detector()

        assertEquals(Result.PASS_THROUGH, d.onTouchEvent(ACTION_DOWN, 10f, 300f, railOpen = false))
        assertEquals(Result.PASS_THROUGH, d.onTouchEvent(ACTION_POINTER_DOWN, 10f, 300f, railOpen = false))
        assertEquals(Result.PASS_THROUGH, d.onTouchEvent(ACTION_MOVE, 100f, 300f, railOpen = false))
        assertEquals(Result.PASS_THROUGH, d.onTouchEvent(ACTION_UP, 100f, 300f, railOpen = false))
    }

    @Test
    fun railAlreadyOpenAlwaysPassesThrough() {
        val d = detector()

        assertEquals(Result.PASS_THROUGH, d.onTouchEvent(ACTION_DOWN, 10f, 300f, railOpen = true))
        assertEquals(Result.PASS_THROUGH, d.onTouchEvent(ACTION_MOVE, 100f, 300f, railOpen = true))
        assertEquals(Result.PASS_THROUGH, d.onTouchEvent(ACTION_CANCEL, 100f, 300f, railOpen = true))
    }

    private fun swipe(allowed: Boolean, vararg points: Pair<Float, Float>): List<SideRailGestureDetector.Result> {
        val d = SideRailGestureDetector(32f, 32f, 21f)
        d.onTouchEvent(SideRailGestureDetector.ACTION_DOWN, 800f, 400f, false, allowed)
        return points.map { (x, y) -> d.onTouchEvent(SideRailGestureDetector.ACTION_MOVE, x, y, false) }
    }

    @Test
    fun shortRightSwipeFromAnywhereOpens() {
        val results = swipe(true, 840f to 404f, 880f to 420f)
        assertEquals(SideRailGestureDetector.Result.CLAIM, results[0])
        assertEquals(SideRailGestureDetector.Result.TRIGGER_OPEN, results[1])
    }

    @Test
    fun leftSwipeDoesNotOpen() {
        val pass = SideRailGestureDetector.Result.PASS_THROUGH
        assertEquals(listOf(pass, pass), swipe(true, 760f to 400f, 500f to 400f))
    }

    @Test
    fun halfFinishedSwipeIsClaimedSoItCannotClick() {
        val d = SideRailGestureDetector(32f, 32f, 21f)
        d.onTouchEvent(SideRailGestureDetector.ACTION_DOWN, 800f, 400f, false, true)
        assertEquals(
            SideRailGestureDetector.Result.CLAIM,
            d.onTouchEvent(SideRailGestureDetector.ACTION_MOVE, 840f, 400f, false)
        )
        assertEquals(
            SideRailGestureDetector.Result.CONSUME,
            d.onTouchEvent(SideRailGestureDetector.ACTION_UP, 840f, 400f, false)
        )
    }

    @Test
    fun sidewaysContentAndVerticalScrollAreLeftAlone() {
        val pass = SideRailGestureDetector.Result.PASS_THROUGH
        assertEquals(listOf(pass), swipe(false, 1100f to 400f))
        assertEquals(listOf(pass, pass), swipe(true, 810f to 460f, 950f to 480f))
    }
}
