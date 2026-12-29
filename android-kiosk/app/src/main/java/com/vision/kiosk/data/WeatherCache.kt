package com.vision.kiosk.data

import com.vision.kiosk.model.WeatherData
import org.json.JSONObject

/**
 * Hava durumu önbelleği arayüzü. Testlerde bellek içi sahte cache
 * enjekte edilir; üretimde [PrefsWeatherCache] kullanılır.
 */
interface WeatherCache {
    fun load(): WeatherData?
    fun save(data: WeatherData)
}

/** Önbelleği `VisionPrefs` içinde org.json olarak saklar; bozuk veri karşısında çökmez. */
class PrefsWeatherCache(private val prefs: VisionPrefs) : WeatherCache {

    override fun load(): WeatherData? {
        val json = prefs.cachedWeatherJson ?: return null
        if (json.isBlank()) return null
        return try {
            val o = JSONObject(json)
            WeatherData(
                temperatureC = o.getDouble("temperatureC"),
                weatherCode = o.getInt("weatherCode"),
                descriptionTr = o.optString("descriptionTr", ""),
                minTempC = o.getDouble("minTempC"),
                maxTempC = o.getDouble("maxTempC"),
                windSpeedKmh = o.getDouble("windSpeedKmh"),
                fetchedAtMillis = o.getLong("fetchedAtMillis"),
                cityName = o.optString("cityName", ""),
                sunriseMinutes = o.optInt("sunriseMinutes", -1),
                sunsetMinutes = o.optInt("sunsetMinutes", -1),
                rainByHour = o.optJSONArray("rainByHour")
                    ?.let { a -> List(a.length()) { a.optInt(it, 0) } }
                    ?: emptyList()
            )
        } catch (e: Exception) {
            null
        }
    }

    override fun save(data: WeatherData) {
        val o = JSONObject()
        o.put("temperatureC", data.temperatureC)
        o.put("weatherCode", data.weatherCode)
        o.put("descriptionTr", data.descriptionTr)
        o.put("minTempC", data.minTempC)
        o.put("maxTempC", data.maxTempC)
        o.put("windSpeedKmh", data.windSpeedKmh)
        o.put("fetchedAtMillis", data.fetchedAtMillis)
        o.put("cityName", data.cityName)
        o.put("sunriseMinutes", data.sunriseMinutes)
        o.put("sunsetMinutes", data.sunsetMinutes)
        o.put("rainByHour", org.json.JSONArray(data.rainByHour))
        prefs.cachedWeatherJson = o.toString()
        prefs.cachedWeatherTimestamp = data.fetchedAtMillis
    }
}
