package com.vision.kiosk.ui

import com.vision.kiosk.data.PrefsWeatherCache
import com.vision.kiosk.data.VisionPrefs
import com.vision.kiosk.model.WeatherData
import com.vision.kiosk.model.VisionTheme
import java.util.Calendar

/** Ekranda o an geçerli olan tema. */
object ActiveTheme {
    /** Bundan eski hava bilgisiyle stil seçilmez. */
    private const val WEATHER_MAX_AGE_MS = 3L * 60L * 60L * 1000L

    fun of(prefs: VisionPrefs): VisionTheme {
        val byDay = prefs.autoThemeDayNight
        val byWeather = prefs.autoThemeWeather
        if (!byDay && !byWeather) return prefs.theme
        val data = PrefsWeatherCache(prefs).load()
        val now = Calendar.getInstance()
        val group = freshGroup(data, now.timeInMillis)
        val weather = group?.takeIf { byWeather }?.let { prefs.weatherTheme(it) }

        val saved = ThemeHold.State.decode(prefs.themeHold)
        var state = ThemeHold.observe(saved, group, data?.fetchedAtMillis ?: 0)
        state = ThemeHold.expire(
            state, group, weather != null,
            if (byDay) lastDayBoundary(now, data) else 0
        )
        if (state != saved) prefs.themeHold = state.encode()
        if (state.held) return prefs.theme

        return ThemeSchedule.resolve(
            fixed = prefs.theme,
            day = if (byDay) prefs.dayTheme else null,
            evening = if (byDay) prefs.eveningTheme else null,
            weather = weather?.takeUnless { ThemeHold.isRejected(state, group) },
            now = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE),
            sunrise = data?.sunriseMinutes ?: -1,
            sunset = data?.sunsetMinutes ?: -1
        )
    }

    /** Elle stil seçimi; otomatik geçiş anahtarları olduğu gibi kalır. */
    fun pick(prefs: VisionPrefs, theme: VisionTheme) {
        of(prefs) // süren yağışı kaydet
        prefs.theme = theme
        if (!prefs.autoThemeDayNight && !prefs.autoThemeWeather) return
        val now = System.currentTimeMillis()
        val state = ThemeHold.State.decode(prefs.themeHold)
        val group = freshGroup(PrefsWeatherCache(prefs).load(), now)
        prefs.themeHold = ThemeHold.pick(state, now, group).encode()
    }

    /** Otomatik geçiş ayarı değişince elle seçim unutulur. */
    fun clearPick(prefs: VisionPrefs) {
        prefs.themeHold = null
    }

    /** Otomatik geçiş açık ama şu an elle seçilen stil gösteriliyor. */
    fun isPicked(prefs: VisionPrefs): Boolean = ThemeHold.State.decode(prefs.themeHold).held

    private fun freshGroup(data: WeatherData?, now: Long): WeatherGroup? = data
        ?.takeIf { now - it.fetchedAtMillis < WEATHER_MAX_AGE_MS }
        ?.let { WeatherGroup.of(it.weatherCode) }

    /** En son geçilen gün doğumu ya da batımı. */
    private fun lastDayBoundary(now: Calendar, data: WeatherData?): Long {
        val sunrise = data?.sunriseMinutes?.takeIf { it >= 0 } ?: ThemeSchedule.DEFAULT_SUNRISE
        val sunset = data?.sunsetMinutes?.takeIf { it >= 0 } ?: ThemeSchedule.DEFAULT_SUNSET
        return listOf(0, -1).flatMap { dayOffset ->
            listOf(sunrise, sunset).map { minutes ->
                (now.clone() as Calendar).apply {
                    add(Calendar.DAY_OF_MONTH, dayOffset)
                    set(Calendar.HOUR_OF_DAY, minutes / 60)
                    set(Calendar.MINUTE, minutes % 60)
                    set(Calendar.SECOND, 0)
                    set(Calendar.MILLISECOND, 0)
                }.timeInMillis
            }
        }.filter { it <= now.timeInMillis }.maxOrNull() ?: 0
    }
}
