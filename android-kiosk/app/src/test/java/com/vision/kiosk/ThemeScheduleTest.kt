package com.vision.kiosk

import com.vision.kiosk.model.VisionTheme.EMBER
import com.vision.kiosk.model.VisionTheme.IVORY
import com.vision.kiosk.model.VisionTheme.PAPER
import com.vision.kiosk.model.VisionTheme.RAIN
import com.vision.kiosk.ui.ThemeSchedule
import com.vision.kiosk.ui.WeatherGroup
import org.junit.Assert.assertEquals
import org.junit.Test

class ThemeScheduleTest {
    private fun at(now: Int, weather: com.vision.kiosk.model.VisionTheme? = null, sunrise: Int = 400, sunset: Int = 1000) =
        ThemeSchedule.resolve(EMBER, PAPER, IVORY, weather, now, sunrise, sunset)

    @Test fun daySwitchesAtSunriseAndSunset() {
        assertEquals(IVORY, at(399))
        assertEquals(PAPER, at(400))
        assertEquals(PAPER, at(999))
        assertEquals(IVORY, at(1000))
    }

    @Test fun unknownSunUsesDefaultHours() {
        assertEquals(IVORY, at(6 * 60 + 59, sunrise = -1, sunset = -1))
        assertEquals(PAPER, at(7 * 60, sunrise = -1, sunset = -1))
    }

    @Test fun weatherWinsOverDayAndNight() {
        assertEquals(RAIN, at(500, weather = RAIN))
        assertEquals(RAIN, at(1200, weather = RAIN))
    }

    @Test fun fixedThemeWhenNothingApplies() {
        assertEquals(EMBER, ThemeSchedule.resolve(EMBER, null, null, null, 500, 400, 1000))
    }

    @Test fun weatherCodesFallIntoGroups() {
        assertEquals(WeatherGroup.CLEAR, WeatherGroup.of(2))
        assertEquals(WeatherGroup.CLOUDY, WeatherGroup.of(45))
        assertEquals(WeatherGroup.RAIN, WeatherGroup.of(95))
        assertEquals(WeatherGroup.SNOW, WeatherGroup.of(85))
    }
}
