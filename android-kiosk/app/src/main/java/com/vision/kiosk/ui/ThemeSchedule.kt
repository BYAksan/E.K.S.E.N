package com.vision.kiosk.ui

import com.vision.kiosk.data.WeatherIconCategory
import com.vision.kiosk.data.WmoCodeMapper
import com.vision.kiosk.model.VisionTheme

/** Stil atanabilen hava grupları. */
enum class WeatherGroup(val key: String) {
    CLEAR("clear"), CLOUDY("cloudy"), RAIN("rain"), SNOW("snow");

    companion object {
        fun of(weatherCode: Int): WeatherGroup = when (WmoCodeMapper.iconCategory(weatherCode)) {
            WeatherIconCategory.CLEAR, WeatherIconCategory.PARTLY_CLOUDY -> CLEAR
            WeatherIconCategory.CLOUDY, WeatherIconCategory.FOG -> CLOUDY
            WeatherIconCategory.DRIZZLE, WeatherIconCategory.RAIN, WeatherIconCategory.STORM -> RAIN
            WeatherIconCategory.SNOW -> SNOW
        }
    }
}

/**
 * O an hangi stilin görüneceği. Öncelik: havaya atanmış stil, sonra
 * gündüz/akşam, sonra elle seçilen sabit stil.
 */
object ThemeSchedule {
    /** Gün doğumu bilinmiyorsa kullanılan saatler. */
    const val DEFAULT_SUNRISE = 7 * 60
    const val DEFAULT_SUNSET = 19 * 60

    fun isDay(now: Int, sunrise: Int, sunset: Int): Boolean {
        val from = if (sunrise >= 0) sunrise else DEFAULT_SUNRISE
        val to = if (sunset >= 0) sunset else DEFAULT_SUNSET
        return now in from until to
    }

    fun resolve(
        fixed: VisionTheme,
        day: VisionTheme?,
        evening: VisionTheme?,
        weather: VisionTheme?,
        now: Int,
        sunrise: Int,
        sunset: Int
    ): VisionTheme = weather
        ?: (if (isDay(now, sunrise, sunset)) day else evening)
        ?: fixed
}
