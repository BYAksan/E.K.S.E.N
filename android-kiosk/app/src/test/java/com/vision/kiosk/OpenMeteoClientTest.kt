package com.vision.kiosk

import com.vision.kiosk.data.OpenMeteoClient
import com.vision.kiosk.data.WeatherCache
import com.vision.kiosk.data.WeatherIconCategory
import com.vision.kiosk.data.WeatherResult
import com.vision.kiosk.data.WmoCodeMapper
import com.vision.kiosk.model.WeatherData
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

class OpenMeteoClientTest {

    /** Bellek içi sahte önbellek (enjekte edilebilirlik testi). */
    private class FakeWeatherCache : WeatherCache {
        var data: WeatherData? = null
        override fun load(): WeatherData? = data
        override fun save(data: WeatherData) {
            this.data = data
        }
    }

    private lateinit var server: MockWebServer
    private lateinit var cache: FakeWeatherCache
    private var now = 1_700_000_000_000L
    private lateinit var client: OpenMeteoClient

    private val forecastJson = """
        {
          "latitude": 41.01,
          "longitude": 28.98,
          "timezone": "Europe/Istanbul",
          "current": {
            "time": "2026-11-28T20:45",
            "temperature_2m": 11.7,
            "weather_code": 61,
            "wind_speed_10m": 18.4
          },
          "daily": {
            "time": ["2026-11-28"],
            "temperature_2m_max": [14.2],
            "temperature_2m_min": [7.9]
          }
        }
    """.trimIndent()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        cache = FakeWeatherCache()
        now = 1_700_000_000_000L
        client = OpenMeteoClient(
            client = OkHttpClient(),
            cache = cache,
            baseUrl = server.url("/").toString().removeSuffix("/"),
            clockMillis = { now }
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun enqueueForecast(code: Int = 200, body: String = forecastJson) {
        server.enqueue(
            MockResponse()
                .setResponseCode(code)
                .addHeader("Content-Type", "application/json")
                .setBody(body)
        )
    }

    // ---------- Parse & WMO ----------

    @Test
    fun fetchWeather_parsesForecastAndTurkishDescription() = runBlocking {
        enqueueForecast()
        val result = client.fetchWeather("İstanbul", 41.0082, 28.9784)
        assertTrue("Beklenen Success, gelen: $result", result is WeatherResult.Success)
        val success = result as WeatherResult.Success
        assertFalse(success.fromCache)
        assertFalse(success.isStale)
        val data = success.data
        assertEquals(11.7, data.temperatureC, 0.0001)
        assertEquals(61, data.weatherCode)
        assertEquals("Yağmurlu", data.descriptionTr)
        assertEquals(14.2, data.maxTempC, 0.0001)
        assertEquals(7.9, data.minTempC, 0.0001)
        assertEquals(18.4, data.windSpeedKmh, 0.0001)
        assertEquals("İstanbul", data.cityName)
        assertEquals(now, data.fetchedAtMillis)

        val request = server.takeRequest(3, TimeUnit.SECONDS)!!
        assertEquals("/v1/forecast", request.requestUrl!!.encodedPath)
        assertEquals("41.0082", request.requestUrl!!.queryParameter("latitude"))
        assertEquals("28.9784", request.requestUrl!!.queryParameter("longitude"))
        assertTrue(request.requestUrl!!.queryParameter("current")!!.contains("weather_code"))
        assertEquals("1", request.requestUrl!!.queryParameter("forecast_days"))
    }

    @Test
    fun wmoCodeMapper_turkishDescriptions() {
        assertEquals("Açık", WmoCodeMapper.describeTr(0))
        assertEquals("Çoğunlukla Açık", WmoCodeMapper.describeTr(1))
        assertEquals("Parçalı Bulutlu", WmoCodeMapper.describeTr(2))
        assertEquals("Kapalı", WmoCodeMapper.describeTr(3))
        assertEquals("Sisli", WmoCodeMapper.describeTr(45))
        assertEquals("Sisli", WmoCodeMapper.describeTr(48))
        assertEquals("Çisenti", WmoCodeMapper.describeTr(51))
        assertEquals("Çisenti", WmoCodeMapper.describeTr(53))
        assertEquals("Çisenti", WmoCodeMapper.describeTr(55))
        assertEquals("Dondurucu Çisenti", WmoCodeMapper.describeTr(56))
        assertEquals("Dondurucu Çisenti", WmoCodeMapper.describeTr(57))
        assertEquals("Yağmurlu", WmoCodeMapper.describeTr(61))
        assertEquals("Yağmurlu", WmoCodeMapper.describeTr(63))
        assertEquals("Kuvvetli Yağmur", WmoCodeMapper.describeTr(65))
        assertEquals("Dondurucu Yağmur", WmoCodeMapper.describeTr(66))
        assertEquals("Dondurucu Yağmur", WmoCodeMapper.describeTr(67))
        assertEquals("Kar Yağışlı", WmoCodeMapper.describeTr(71))
        assertEquals("Kar Yağışlı", WmoCodeMapper.describeTr(73))
        assertEquals("Kar Yağışlı", WmoCodeMapper.describeTr(75))
        assertEquals("Kar Yağışlı", WmoCodeMapper.describeTr(77))
        assertEquals("Sağanak Yağışlı", WmoCodeMapper.describeTr(80))
        assertEquals("Sağanak Yağışlı", WmoCodeMapper.describeTr(81))
        assertEquals("Sağanak Yağışlı", WmoCodeMapper.describeTr(82))
        assertEquals("Kar Sağanağı", WmoCodeMapper.describeTr(85))
        assertEquals("Kar Sağanağı", WmoCodeMapper.describeTr(86))
        assertEquals("Gök Gürültülü Fırtına", WmoCodeMapper.describeTr(95))
        assertEquals("Gök Gürültülü Fırtına", WmoCodeMapper.describeTr(96))
        assertEquals("Gök Gürültülü Fırtına", WmoCodeMapper.describeTr(99))
        assertEquals("Bilinmeyen", WmoCodeMapper.describeTr(999))
        assertEquals("Bilinmeyen", WmoCodeMapper.describeTr(-1))
    }

    @Test
    fun wmoCodeMapper_iconCategories() {
        assertEquals(WeatherIconCategory.CLEAR, WmoCodeMapper.iconCategory(0))
        assertEquals(WeatherIconCategory.CLEAR, WmoCodeMapper.iconCategory(1))
        assertEquals(WeatherIconCategory.PARTLY_CLOUDY, WmoCodeMapper.iconCategory(2))
        assertEquals(WeatherIconCategory.CLOUDY, WmoCodeMapper.iconCategory(3))
        assertEquals(WeatherIconCategory.FOG, WmoCodeMapper.iconCategory(45))
        assertEquals(WeatherIconCategory.FOG, WmoCodeMapper.iconCategory(48))
        assertEquals(WeatherIconCategory.DRIZZLE, WmoCodeMapper.iconCategory(51))
        assertEquals(WeatherIconCategory.DRIZZLE, WmoCodeMapper.iconCategory(57))
        assertEquals(WeatherIconCategory.RAIN, WmoCodeMapper.iconCategory(61))
        assertEquals(WeatherIconCategory.RAIN, WmoCodeMapper.iconCategory(65))
        assertEquals(WeatherIconCategory.RAIN, WmoCodeMapper.iconCategory(82))
        assertEquals(WeatherIconCategory.SNOW, WmoCodeMapper.iconCategory(71))
        assertEquals(WeatherIconCategory.SNOW, WmoCodeMapper.iconCategory(77))
        assertEquals(WeatherIconCategory.SNOW, WmoCodeMapper.iconCategory(85))
        assertEquals(WeatherIconCategory.STORM, WmoCodeMapper.iconCategory(95))
        assertEquals(WeatherIconCategory.STORM, WmoCodeMapper.iconCategory(99))
    }

    // ---------- Önbellek ----------

    @Test
    fun cacheHitWithin30Minutes_noSecondHttpRequest() = runBlocking {
        enqueueForecast()
        val first = client.fetchWeather("İstanbul", 41.0082, 28.9784)
        assertTrue(first is WeatherResult.Success)
        assertFalse((first as WeatherResult.Success).fromCache)
        assertEquals(1, server.requestCount)

        now += 29 * 60 * 1000L // 29 dk sonra
        val second = client.fetchWeather("İstanbul", 41.0082, 28.9784)
        assertTrue(second is WeatherResult.Success)
        val secondSuccess = second as WeatherResult.Success
        assertTrue("29 dk içinde önbellekten dönmeli", secondSuccess.fromCache)
        assertFalse(secondSuccess.isStale)
        assertEquals("İkinci çağrıda sunucuya istek gitmemeli", 1, server.requestCount)
    }

    @Test
    fun cacheExpiresAfter30Minutes_newRequestGoesOut() = runBlocking {
        enqueueForecast()
        enqueueForecast()
        client.fetchWeather("İstanbul", 41.0082, 28.9784)
        now += 30 * 60 * 1000L // tam 30 dk -> artık taze değil
        val second = client.fetchWeather("İstanbul", 41.0082, 28.9784)
        assertTrue(second is WeatherResult.Success)
        assertFalse((second as WeatherResult.Success).fromCache)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun forceRefresh_bypassesCache() = runBlocking {
        enqueueForecast()
        enqueueForecast()
        client.fetchWeather("İstanbul", 41.0082, 28.9784)
        val second = client.fetchWeather("İstanbul", 41.0082, 28.9784, forceRefresh = true)
        assertTrue(second is WeatherResult.Success)
        assertFalse((second as WeatherResult.Success).fromCache)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun differentCity_doesNotUseCache() = runBlocking {
        enqueueForecast()
        enqueueForecast()
        client.fetchWeather("İstanbul", 41.0082, 28.9784)
        val other = client.fetchWeather("Ankara", 39.9334, 32.8597)
        assertTrue(other is WeatherResult.Success)
        assertFalse((other as WeatherResult.Success).fromCache)
        assertEquals(2, server.requestCount)
    }

    // ---------- Ağ hatası: stale fallback, asla sahte veri ----------

    @Test
    fun networkError_fallsBackToStaleCache() = runBlocking {
        enqueueForecast()
        client.fetchWeather("İstanbul", 41.0082, 28.9784)
        assertEquals(1, server.requestCount)

        server.shutdown() // ağ kesildi
        val result = client.fetchWeather("İstanbul", 41.0082, 28.9784, forceRefresh = true)
        assertTrue("Stale önbellek dönmeli, gelen: $result", result is WeatherResult.Success)
        val success = result as WeatherResult.Success
        assertTrue(success.isStale)
        assertTrue(success.fromCache)
        assertEquals(11.7, success.data.temperatureC, 0.0001)
    }

    @Test
    fun networkError_withoutCache_returnsCleanOffline() = runBlocking {
        server.shutdown()
        val result = client.fetchWeather("İstanbul", 41.0082, 28.9784)
        assertTrue("Önbellek yokken temiz hata beklenir, gelen: $result", result is WeatherResult.Offline)
    }

    @Test
    fun httpError_fallsBackToStaleCache() = runBlocking {
        enqueueForecast()
        client.fetchWeather("İstanbul", 41.0082, 28.9784)
        server.enqueue(MockResponse().setResponseCode(500).setBody("boom"))
        val result = client.fetchWeather("İstanbul", 41.0082, 28.9784, forceRefresh = true)
        assertTrue(result is WeatherResult.Success)
        assertTrue((result as WeatherResult.Success).isStale)
    }

    @Test
    fun httpError_withoutCache_returnsCleanError() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(503).setBody("down"))
        val result = client.fetchWeather("İstanbul", 41.0082, 28.9784)
        assertTrue("Önbellek yokken Error beklenir, gelen: $result", result is WeatherResult.Error)
    }

    @Test
    fun brokenForecastJson_doesNotCrashAndDoesNotFabricate() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("not json"))
        val result = client.fetchWeather("İstanbul", 41.0082, 28.9784)
        assertTrue(result is WeatherResult.Error || result is WeatherResult.Offline)
    }
}
