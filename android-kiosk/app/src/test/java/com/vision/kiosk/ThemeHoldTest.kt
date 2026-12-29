package com.vision.kiosk

import com.vision.kiosk.ui.ThemeHold
import com.vision.kiosk.ui.WeatherGroup.CLEAR
import com.vision.kiosk.ui.WeatherGroup.RAIN
import com.vision.kiosk.ui.WeatherGroup.SNOW
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeHoldTest {
    private val hour = 3_600_000L
    private val t0 = 1_000 * hour

    private fun expire(s: ThemeHold.State, g: com.vision.kiosk.ui.WeatherGroup, boundary: Long = 0) =
        ThemeHold.expire(s, g, true, boundary)

    @Test fun pickInDryWeatherStaysUntilRainStarts() {
        var s = ThemeHold.pick(ThemeHold.State(), t0, CLEAR)
        assertTrue(expire(s, CLEAR).held)
        s = ThemeHold.observe(s, RAIN, t0 + hour)
        s = expire(s, RAIN)
        assertFalse(s.held)
        assertFalse(ThemeHold.isRejected(s, RAIN))
    }

    @Test fun pickDuringRainKeepsThatRainAway() {
        var s = ThemeHold.observe(ThemeHold.State(), RAIN, t0)
        s = ThemeHold.pick(s, t0 + 60, RAIN)
        // kısa ara, sonra yine yağmur: aynı yağmur
        s = ThemeHold.observe(s, RAIN, t0 + 2 * hour)
        assertTrue(expire(s, RAIN).held)
        assertTrue(ThemeHold.isRejected(s, RAIN))
    }

    @Test fun rainAfterLongPauseIsNew() {
        var s = ThemeHold.observe(ThemeHold.State(), RAIN, t0)
        s = ThemeHold.pick(s, t0, RAIN)
        s = ThemeHold.observe(s, RAIN, t0 + 4 * hour)
        assertFalse(ThemeHold.isRejected(s, RAIN))
        assertFalse(expire(s, RAIN).held)
    }

    @Test fun snowIsANewEventAfterRejectedRain() {
        var s = ThemeHold.observe(ThemeHold.State(), RAIN, t0)
        s = ThemeHold.pick(s, t0, RAIN)
        s = ThemeHold.observe(s, SNOW, t0 + hour)
        assertFalse(expire(s, SNOW).held)
    }

    @Test fun dayTurnEndsPickButNotRejection() {
        var s = ThemeHold.observe(ThemeHold.State(), RAIN, t0)
        s = ThemeHold.pick(s, t0, RAIN)
        assertTrue(expire(s, RAIN, boundary = t0 - 1).held)
        s = expire(s, RAIN, boundary = t0 + 1)
        assertFalse(s.held)
        assertTrue(ThemeHold.isRejected(s, RAIN))
    }

    @Test fun rainWithoutAssignedStyleDoesNotEndPick() {
        var s = ThemeHold.pick(ThemeHold.State(), t0, CLEAR)
        s = ThemeHold.observe(s, RAIN, t0 + hour)
        assertTrue(ThemeHold.expire(s, RAIN, false, 0).held)
    }

    @Test fun stateSurvivesRestart() {
        val s = ThemeHold.pick(ThemeHold.observe(ThemeHold.State(), RAIN, t0), t0, RAIN)
        assertEquals(s, ThemeHold.State.decode(s.encode()))
        assertEquals(ThemeHold.State(), ThemeHold.State.decode(null))
    }
}
