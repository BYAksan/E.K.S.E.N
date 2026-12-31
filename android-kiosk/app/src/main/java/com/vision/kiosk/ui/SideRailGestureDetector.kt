package com.vision.kiosk.ui

import kotlin.math.abs

/**
 * Pure-Kotlin gesture detector for opening the overlay side rail: a swipe right from the left
 * edge, or a longer swipe left from anywhere that has nothing to scroll sideways.
 *
 * Keeps the active edge zone narrow ([EDGE_SWIPE_ZONE_DP]) so horizontal gestures on cards
 * or charts inside the content area are never hijacked. Normal taps inside the edge zone
 * (outside the edge handle) are NOT consumed on ACTION_DOWN and pass through to content.
 */
class SideRailGestureDetector(
    private val edgeZonePx: Float,
    private val triggerDistancePx: Float,
    private val cancelVerticalPx: Float,
    private val leftSwipeDistancePx: Float = triggerDistancePx * LEFT_SWIPE_DISTANCE_FACTOR
) {
    enum class Result {
        /** Pass the event through to the view hierarchy unchanged. */
        PASS_THROUGH,
        /** Left-edge swipe right recognized: cancel child touch, open rail, and consume this event. */
        TRIGGER_OPEN,
        /** Consume remaining events of an already-triggered swipe gesture. */
        CONSUME
    }

    private var tracking = false
    private var trackingLeft = false
    private var triggered = false
    private var startX = 0f
    private var startY = 0f

    fun reset() {
        tracking = false
        trackingLeft = false
        triggered = false
    }

    /** [leftSwipeAllowed] yalnız ACTION_DOWN'da okunur: parmağın altında yana kayan bir şey yoksa true. */
    fun onTouchEvent(
        actionMasked: Int,
        x: Float,
        y: Float,
        railOpen: Boolean,
        leftSwipeAllowed: Boolean = false
    ): Result {
        if (railOpen) {
            reset()
            return Result.PASS_THROUGH
        }

        return when (actionMasked) {
            ACTION_DOWN -> {
                triggered = false
                tracking = x <= edgeZonePx
                trackingLeft = leftSwipeAllowed
                startX = x
                startY = y
                Result.PASS_THROUGH
            }

            ACTION_POINTER_DOWN -> {
                if (triggered) {
                    Result.CONSUME
                } else {
                    tracking = false
                    trackingLeft = false
                    Result.PASS_THROUGH
                }
            }

            ACTION_MOVE -> {
                if (triggered) return Result.CONSUME
                if (!tracking && !trackingLeft) return Result.PASS_THROUGH

                val dx = x - startX
                val dy = abs(y - startY)
                val fromEdge = tracking && dx >= triggerDistancePx && dx > dy * HORIZONTAL_DOMINANCE_RATIO
                val toLeft = trackingLeft && -dx >= leftSwipeDistancePx && -dx > dy * HORIZONTAL_DOMINANCE_RATIO
                when {
                    fromEdge || toLeft -> {
                        tracking = false
                        trackingLeft = false
                        triggered = true
                        Result.TRIGGER_OPEN
                    }
                    dy > cancelVerticalPx && dy > abs(dx) -> {
                        tracking = false
                        trackingLeft = false
                        Result.PASS_THROUGH
                    }
                    else -> Result.PASS_THROUGH
                }
            }

            ACTION_UP, ACTION_CANCEL -> {
                val wasTriggered = triggered
                reset()
                if (wasTriggered) Result.CONSUME else Result.PASS_THROUGH
            }

            else -> if (triggered) Result.CONSUME else Result.PASS_THROUGH
        }
    }

    companion object {
        const val EDGE_SWIPE_ZONE_DP = 24f
        const val EDGE_SWIPE_TRIGGER_DP = 24f
        const val EDGE_SWIPE_CANCEL_Y_DP = 16f
        /** Ekranın ortasından sola çekme, yanlışlıkla açılmasın diye kenar hareketinden uzun. */
        private const val LEFT_SWIPE_DISTANCE_FACTOR = 4f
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
