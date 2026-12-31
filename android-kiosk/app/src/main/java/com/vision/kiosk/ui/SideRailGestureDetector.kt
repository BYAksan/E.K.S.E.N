package com.vision.kiosk.ui

import kotlin.math.abs

/**
 * Pure-Kotlin gesture detector for opening the overlay side rail: a swipe right from the left
 * edge, or a sideways swipe in either direction from anywhere that has nothing to scroll sideways.
 * Such a swipe is claimed early, so a half-finished one never turns into a tap on a row.
 *
 * Keeps the active edge zone narrow ([EDGE_SWIPE_ZONE_DP]) so horizontal gestures on cards
 * or charts inside the content area are never hijacked. Normal taps inside the edge zone
 * (outside the edge handle) are NOT consumed on ACTION_DOWN and pass through to content.
 */
class SideRailGestureDetector(
    private val edgeZonePx: Float,
    private val triggerDistancePx: Float,
    private val cancelVerticalPx: Float,
    private val swipeDistancePx: Float = triggerDistancePx * SWIPE_DISTANCE_FACTOR
) {
    enum class Result {
        /** Pass the event through to the view hierarchy unchanged. */
        PASS_THROUGH,
        /** Left-edge swipe right recognized: cancel child touch, open rail, and consume this event. */
        TRIGGER_OPEN,
        /** A sideways swipe has started: cancel the child touch so it cannot click, keep tracking. */
        CLAIM,
        /** Consume remaining events of an already-claimed or triggered swipe gesture. */
        CONSUME
    }

    private var tracking = false
    private var trackingAnywhere = false
    private var claimed = false
    private var triggered = false
    private var startX = 0f
    private var startY = 0f

    fun reset() {
        tracking = false
        trackingAnywhere = false
        claimed = false
        triggered = false
    }

    /** [swipeAllowed] yalnız ACTION_DOWN'da okunur: parmağın altında yana kayan bir şey yoksa true. */
    fun onTouchEvent(
        actionMasked: Int,
        x: Float,
        y: Float,
        railOpen: Boolean,
        swipeAllowed: Boolean = false
    ): Result {
        if (railOpen) {
            reset()
            return Result.PASS_THROUGH
        }

        return when (actionMasked) {
            ACTION_DOWN -> {
                triggered = false
                claimed = false
                tracking = x <= edgeZonePx
                trackingAnywhere = swipeAllowed
                startX = x
                startY = y
                Result.PASS_THROUGH
            }

            ACTION_POINTER_DOWN -> {
                tracking = false
                trackingAnywhere = false
                if (triggered || claimed) Result.CONSUME else Result.PASS_THROUGH
            }

            ACTION_MOVE -> {
                if (triggered) return Result.CONSUME
                val idle = if (claimed) Result.CONSUME else Result.PASS_THROUGH
                if (!tracking && !trackingAnywhere) return idle

                val dx = x - startX
                val dy = abs(y - startY)
                val sideways = abs(dx) > dy * HORIZONTAL_DOMINANCE_RATIO
                val fromEdge = tracking && sideways && dx >= triggerDistancePx
                val anywhere = trackingAnywhere && sideways && abs(dx) >= swipeDistancePx
                if (fromEdge || anywhere) {
                    tracking = false
                    trackingAnywhere = false
                    triggered = true
                    return Result.TRIGGER_OPEN
                }
                // Dikey kaydırma: kenar hareketi erken, ortadan çekme daha geç vazgeçer (parmak titremesi).
                if (dy > cancelVerticalPx && dy > abs(dx)) tracking = false
                if (dy > cancelVerticalPx * 2 && dy > abs(dx)) trackingAnywhere = false
                if (trackingAnywhere && !claimed && sideways && abs(dx) >= triggerDistancePx) {
                    claimed = true
                    return Result.CLAIM
                }
                idle
            }

            ACTION_UP, ACTION_CANCEL -> {
                val wasTriggered = triggered || claimed
                reset()
                if (wasTriggered) Result.CONSUME else Result.PASS_THROUGH
            }

            else -> if (triggered || claimed) Result.CONSUME else Result.PASS_THROUGH
        }
    }

    companion object {
        const val EDGE_SWIPE_ZONE_DP = 24f
        const val EDGE_SWIPE_TRIGGER_DP = 24f
        const val EDGE_SWIPE_CANCEL_Y_DP = 16f
        /** Ortadan çekme, yanlışlıkla açılmasın diye kenar hareketinden uzun (48dp). */
        private const val SWIPE_DISTANCE_FACTOR = 2f
        private const val HORIZONTAL_DOMINANCE_RATIO = 1.5f

        // Mirror android.view.MotionEvent constants to keep this class pure Kotlin for JVM unit tests.
        const val ACTION_DOWN = 0
        const val ACTION_UP = 1
        const val ACTION_MOVE = 2
        const val ACTION_CANCEL = 3
        const val ACTION_POINTER_DOWN = 5

        fun create(density: Float, touchSlopPx: Float = 0f): SideRailGestureDetector {
            val d = density.coerceAtLeast(1f)
            val edgeZone = EDGE_SWIPE_ZONE_DP * d
            val trigger = maxOf(EDGE_SWIPE_TRIGGER_DP * d, touchSlopPx)
            val cancelY = maxOf(EDGE_SWIPE_CANCEL_Y_DP * d, touchSlopPx)
            return SideRailGestureDetector(edgeZone, trigger, cancelY)
        }
    }
}
