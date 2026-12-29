package com.vision.kiosk.util

/**
 * Pure-Kotlin state machine for Idle Eco Kehribar mode.
 * Transitions to eco after [timeoutMinutes] of inactivity when not [suppressed]
 * (e.g. during active WebView video, AI streaming, or active Night Mode).
 */
class IdleEcoController(
    timeoutMinutes: Int = DEFAULT_TIMEOUT_MINUTES,
    initialNowMs: Long = 0L
) {
    var timeoutMinutes: Int = timeoutMinutes.coerceAtLeast(0)
        private set

    var isEcoActive: Boolean = false
        private set

    private var lastInteractionMs: Long = initialNowMs

    fun setTimeoutMinutes(minutes: Int) {
        timeoutMinutes = minutes.coerceAtLeast(0)
        if (timeoutMinutes == 0) {
            isEcoActive = false
        }
    }

    /** Records user interaction and returns true if this exited eco mode. */
    fun recordInteraction(nowMs: Long): Boolean {
        lastInteractionMs = nowMs
        if (isEcoActive) {
            isEcoActive = false
            return true
        }
        return false
    }

    /**
     * Evaluates elapsed idle time. Returns true only on the transition into eco mode.
     * Never enters eco when [timeoutMinutes] <= 0 or [suppressed] is true.
     */
    fun tick(nowMs: Long, suppressed: Boolean): Boolean {
        if (timeoutMinutes <= 0 || suppressed || isEcoActive) return false
        val thresholdMs = timeoutMinutes * 60_000L
        if (nowMs - lastInteractionMs >= thresholdMs) {
            isEcoActive = true
            return true
        }
        return false
    }

    companion object {
        const val DEFAULT_TIMEOUT_MINUTES = 90
    }
}
