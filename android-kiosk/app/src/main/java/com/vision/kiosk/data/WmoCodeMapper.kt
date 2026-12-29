package com.vision.kiosk.data

/** Hava durumu ikon kategorileri (UI katmanının çizeceği semboller). */
enum class WeatherIconCategory {
    CLEAR, PARTLY_CLOUDY, CLOUDY, FOG, DRIZZLE, RAIN, SNOW, STORM
}

/** Open-Meteo `weather_code` (WMO) -> Türkçe açıklama + ikon kategorisi. */
object WmoCodeMapper {

    fun describeTr(code: Int): String = when (code) {
        0 -> "Açık"
        1 -> "Çoğunlukla Açık"
        2 -> "Parçalı Bulutlu"
        3 -> "Kapalı"
        45, 48 -> "Sisli"
        51, 53, 55 -> "Çisenti"
        56, 57 -> "Dondurucu Çisenti"
        61, 63 -> "Yağmurlu"
        65 -> "Kuvvetli Yağmur"
        66, 67 -> "Dondurucu Yağmur"
        71, 73, 75, 77 -> "Kar Yağışlı"
        80, 81, 82 -> "Sağanak Yağışlı"
        85, 86 -> "Kar Sağanağı"
        95, 96, 99 -> "Gök Gürültülü Fırtına"
        else -> "Bilinmeyen"
    }

    fun iconCategory(code: Int): WeatherIconCategory = when (code) {
        0, 1 -> WeatherIconCategory.CLEAR
        2 -> WeatherIconCategory.PARTLY_CLOUDY
        3 -> WeatherIconCategory.CLOUDY
        45, 48 -> WeatherIconCategory.FOG
        51, 53, 55, 56, 57 -> WeatherIconCategory.DRIZZLE
        61, 63, 65, 66, 67, 80, 81, 82 -> WeatherIconCategory.RAIN
        71, 73, 75, 77, 85, 86 -> WeatherIconCategory.SNOW
        95, 96, 99 -> WeatherIconCategory.STORM
        else -> WeatherIconCategory.CLOUDY
    }
}
