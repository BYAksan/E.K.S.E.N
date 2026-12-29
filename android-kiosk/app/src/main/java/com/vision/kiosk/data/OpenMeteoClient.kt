package com.vision.kiosk.data

import com.vision.kiosk.model.WeatherData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException

/** Open-Meteo çağrısı sonucu. Asla sahte veri üretmez. */
sealed class WeatherResult {
    data class Success(
        val data: WeatherData,
        val fromCache: Boolean = false,
        val isStale: Boolean = false
    ) : WeatherResult()

    data class Offline(val reason: String) : WeatherResult()
    data class Error(val message: String) : WeatherResult()
}

/**
 * Open-Meteo hava durumu istemcisi (API anahtarsız).
 * 30 dakikalık yerel önbellek kullanır; ağ/API hatasında önbellekte
 * veri varsa onu `isStale = true` ile döner, yoksa temiz hata durumu döner.
 */
class OpenMeteoClient(
    private val client: OkHttpClient,
    private val cache: WeatherCache,
    private val baseUrl: String = "https://api.open-meteo.com",
    private val clockMillis: () -> Long = { System.currentTimeMillis() }
) {
    companion object {
        const val CACHE_TTL_MS = 30L * 60L * 1000L
    }

    suspend fun fetchWeather(
        cityName: String,
        latitude: Double,
        longitude: Double,
        forceRefresh: Boolean = false
    ): WeatherResult = withContext(Dispatchers.IO) {
        val now = clockMillis()
        if (!forceRefresh) {
            val cached = cache.load()
            if (cached != null &&
                cached.cityName == cityName &&
                now - cached.fetchedAtMillis in 0..<CACHE_TTL_MS
            ) {
                return@withContext WeatherResult.Success(cached, fromCache = true)
            }
        }

        val url = buildString {
            append(baseUrl.trim().trimEnd('/'))
            append("/v1/forecast?latitude=").append(latitude)
            append("&longitude=").append(longitude)
            append("&current=temperature_2m,weather_code,wind_speed_10m")
            append("&daily=temperature_2m_max,temperature_2m_min,sunrise,sunset")
            append("&hourly=precipitation_probability")
            append("&timezone=auto&forecast_days=1")
        }
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .get()
            .build()

        try {
            client.newCall(request).execute().use { response ->
                val body = response.body?.string() ?: ""
                if (!response.isSuccessful) {
                    return@withContext staleOrError(
                        "HTTP ${response.code}: ${body.trim().ifBlank { response.message }}", isOffline = false)
                }
                try {
                    val data = parseForecast(body, cityName, clockMillis())
                    cache.save(data)
                    WeatherResult.Success(data, fromCache = false)
                } catch (e: Exception) {
                    staleOrError("Yanıt çözümlenemedi: ${e.message}", isOffline = false)
                }
            }
        } catch (e: IOException) {
            staleOrError("Ağ hatası: ${e.message ?: e.javaClass.simpleName}", isOffline = true)
        } catch (e: Exception) {
            staleOrError("İstek tamamlanamadı: ${e.message ?: e.javaClass.simpleName}", isOffline = true)
        }
    }

    /** Ağ/API hatasında: önbellekte veri varsa stale döner, yoksa temiz hata. */
    private fun staleOrError(reason: String, isOffline: Boolean): WeatherResult {
        val stale = cache.load()
        return if (stale != null) {
            WeatherResult.Success(stale, fromCache = true, isStale = true)
        } else if (isOffline) {
            WeatherResult.Offline(reason)
        } else {
            WeatherResult.Error(reason)
        }
    }

    /** "2026-12-28T07:52" -> 472; çözülemezse -1. */
    private fun minutesOfIso(value: String?): Int {
        val time = value?.substringAfter('T', "") ?: ""
        val hour = time.substringBefore(':').toIntOrNull() ?: return -1
        val minute = time.substringAfter(':', "").take(2).toIntOrNull() ?: return -1
        return hour * 60 + minute
    }

    private fun parseForecast(json: String, cityName: String, fetchedAtMillis: Long): WeatherData {
        val root = JSONObject(json)
        if (root.optBoolean("error", false)) {
            throw IllegalArgumentException(root.optString("reason", "Open-Meteo hatası"))
        }
        val current = root.getJSONObject("current")
        val temperature = current.getDouble("temperature_2m")
        val code = current.optInt("weather_code", -1)
        val wind = current.optDouble("wind_speed_10m", 0.0)
        val daily = root.optJSONObject("daily")
        val maxArr = daily?.optJSONArray("temperature_2m_max")
        val minArr = daily?.optJSONArray("temperature_2m_min")
        val max = if (maxArr != null && maxArr.length() > 0) maxArr.optDouble(0, temperature) else temperature
        val min = if (minArr != null && minArr.length() > 0) minArr.optDouble(0, temperature) else temperature
        val rain = root.optJSONObject("hourly")?.optJSONArray("precipitation_probability")
        return WeatherData(
            temperatureC = temperature,
            weatherCode = code,
            descriptionTr = WmoCodeMapper.describeTr(code),
            minTempC = min,
            maxTempC = max,
            windSpeedKmh = wind,
            fetchedAtMillis = fetchedAtMillis,
            cityName = cityName,
            sunriseMinutes = minutesOfIso(daily?.optJSONArray("sunrise")?.optString(0)),
            sunsetMinutes = minutesOfIso(daily?.optJSONArray("sunset")?.optString(0)),
            rainByHour = if (rain == null) emptyList() else List(minOf(rain.length(), 24)) { rain.optInt(it, 0) }
        )
    }
}
