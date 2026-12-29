package com.vision.kiosk.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IdleEcoControllerTest {

    @Test
    fun entersEcoAfterTimeoutAndExitsOnInteraction() {
        val controller = IdleEcoController(timeoutMinutes = 10, initialNowMs = 1_000L)
        assertFalse(controller.isEcoActive)

        // Just before threshold
        assertFalse(controller.tick(1_000L + 9 * 60_000L + 59_999L, suppressed = false))
        assertFalse(controller.isEcoActive)

        // Exactly at threshold -> transitions true once
        assertTrue(controller.tick(1_000L + 10 * 60_000L, suppressed = false))
        assertTrue(controller.isEcoActive)

        // Subsequent ticks while already eco return false
        assertFalse(controller.tick(1_000L + 12 * 60_000L, suppressed = false))

        // Interaction exits eco and resets timer
        assertTrue(controller.recordInteraction(1_000L + 12 * 60_000L))
        assertFalse(controller.isEcoActive)
        assertFalse(controller.recordInteraction(1_000L + 12 * 60_000L + 500L))
    }

    @Test
    fun suppressedPreventsEnteringEco() {
        val controller = IdleEcoController(timeoutMinutes = 5, initialNowMs = 0L)
        assertFalse(controller.tick(10 * 60_000L, suppressed = true))
        assertFalse(controller.isEcoActive)

        // Unsuppressed afterwards enters eco immediately because timer elapsed
        assertTrue(controller.tick(10 * 60_000L + 100L, suppressed = false))
        assertTrue(controller.isEcoActive)
    }

    @Test
    fun disabledTimeoutNeverEntersEcoAndClearsActive() {
        val controller = IdleEcoController(timeoutMinutes = 5, initialNowMs = 0L)
        assertTrue(controller.tick(6 * 60_000L, suppressed = false))
        assertTrue(controller.isEcoActive)

        controller.setTimeoutMinutes(0)
        assertEquals(0, controller.timeoutMinutes)
        assertFalse(controller.isEcoActive)
        assertFalse(controller.tick(60 * 60_000L, suppressed = false))
        assertFalse(controller.isEcoActive)
    }
}
