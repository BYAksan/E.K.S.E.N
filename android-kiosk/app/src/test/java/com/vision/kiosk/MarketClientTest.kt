package com.vision.kiosk

import com.vision.kiosk.data.ApiResult
import com.vision.kiosk.data.MarketCache
import com.vision.kiosk.data.MarketClient
import com.vision.kiosk.data.MarketResult
import com.vision.kiosk.model.MarketQuote
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class MarketClientTest {

    private class FakeMarketCache : MarketCache {
        var quotes: List<MarketQuote>? = null
        var ts: Long = 0L
        override fun load(): List<MarketQuote>? = quotes
        override fun loadTimestamp(): Long = ts
        override fun save(quotes: List<MarketQuote>, timestampMs: Long) {
            this.quotes = quotes
            this.ts = timestampMs
        }
    }

    private lateinit var server: MockWebServer
    private lateinit var cache: FakeMarketCache
    private val istanbul = ZoneId.of("Europe/Istanbul")
    // Monday 2026-12-21 12:00 Istanbul (BIST + FX + Crypto all open)
    private val weekdayOpenMs = ZonedDateTime.of(2026, 12, 21, 12, 0, 0, 0, istanbul).toInstant().toEpochMilli()
    // Saturday 2026-12-26 12:00 Istanbul (BIST + FX closed, Crypto open)
    private val weekendClosedMs = ZonedDateTime.of(2026, 12, 26, 12, 0, 0, 0, istanbul).toInstant().toEpochMilli()
    private var now = weekdayOpenMs
    private lateinit var client: MarketClient

    private fun chartJson(
        price: Double,
        prevClose: Double,
        currency: String,
        dayLow: Double? = null,
        dayHigh: Double? = null
    ): String {
        val lowPart = if (dayLow != null) ""","regularMarketDayLow": $dayLow""" else ""
        val highPart = if (dayHigh != null) ""","regularMarketDayHigh": $dayHigh""" else ""
        return """
        {
          "chart": {
            "result": [
              {
                "meta": {
                  "currency": "$currency",
                  "regularMarketPrice": $price,
                  "chartPreviousClose": $prevClose$lowPart$highPart
                },
                "indicators": {
                  "quote": [{"close": [$prevClose, $price]}]
                }
              }
            ],
            "error": null
          }
        }
        """.trimIndent()
    }

    private fun historyJson(
        timestamps: List<Long>,
        closes: List<Double>,
        dayLow: Double,
        dayHigh: Double
    ): String = """
        {
          "chart": {
            "result": [
              {
                "meta": {
                  "regularMarketDayLow": $dayLow,
                  "regularMarketDayHigh": $dayHigh
                },
                "timestamp": ${timestamps.joinToString(",", "[", "]")},
                "indicators": {
                  "quote": [{"close": ${closes.joinToString(",", "[", "]")}}]
                }
              }
            ],
            "error": null
          }
        }
    """.trimIndent()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        cache = FakeMarketCache()
        now = weekdayOpenMs
        client = MarketClient(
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

    private fun installDefaultDispatcher() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                val isHistory = path.contains("range=5d")
                if (isHistory) {
                    return when {
                        path.contains("GC%3DF") || path.contains("GC=F") ->
                            MockResponse().setResponseCode(200).setBody(
                                historyJson(listOf(100L, 200L, 300L), listOf(2600.0, 2625.0, 2650.0), 2595.0, 2660.0)
                            )
                        path.contains("USDTRY%3DX") || path.contains("USDTRY=X") ->
                            MockResponse().setResponseCode(200).setBody(
                                historyJson(listOf(100L, 200L, 300L), listOf(34.0, 34.5, 35.0), 33.9, 35.2)
                            )
                        path.contains("BTC-USD") ->
                            MockResponse().setResponseCode(200).setBody(
                                historyJson(listOf(100L, 200L, 300L), listOf(91000.0, 93000.0, 95000.0), 90500.0, 95500.0)
                            )
                        else -> MockResponse().setResponseCode(404)
                    }
                }
                return when {
                    path.contains("USDTRY%3DX") || path.contains("USDTRY=X") ->
                        MockResponse().setResponseCode(200).setBody(chartJson(35.0, 34.0, "TRY", 34.1, 35.2))
                    path.contains("EURTRY%3DX") || path.contains("EURTRY=X") ->
                        MockResponse().setResponseCode(200).setBody(chartJson(38.0, 38.0, "TRY", 37.8, 38.3))
                    path.contains("GC%3DF") || path.contains("GC=F") ->
                        MockResponse().setResponseCode(200).setBody(chartJson(2650.0, 2600.0, "USD", 2590.0, 2660.0))
                    path.contains("XU100.IS") ->
                        MockResponse().setResponseCode(200).setBody(chartJson(9850.0, 10000.0, "TRY", 9800.0, 10050.0))
                    path.contains("BTC-USD") ->
                        MockResponse().setResponseCode(200).setBody(chartJson(95000.0, 90000.0, "USD", 89500.0, 95500.0))
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
    }

    @Test
    fun fetchMixedWatchlist_computesGramAltinDayRangeAndReusesUsdTry() = runBlocking {
        installDefaultDispatcher()
        val result = client.fetchQuotes(
            listOf("USDTRY=X", "EURTRY=X", "GRAM_ALTIN", "XU100.IS", "BTC-USD")
        )
        assertTrue("Expected Success, got $result", result is MarketResult.Success)
        val success = result as MarketResult.Success
        assertFalse(success.fromCache)
        assertFalse(success.isStale)
        assertEquals(5, success.quotes.size)
        // 5 unique Yahoo endpoints: USDTRY=X, EURTRY=X, GC=F, XU100.IS, BTC-USD
        assertEquals(5, server.requestCount)

        val bySym = success.quotes.associateBy { it.symbol }
        assertEquals("USD/TRY", bySym["USDTRY=X"]!!.displayName)
        assertEquals("Gram Altın", bySym["GRAM_ALTIN"]!!.displayName)
        assertEquals("BIST 100", bySym["XU100.IS"]!!.displayName)
        assertEquals("Bitcoin", bySym["BTC-USD"]!!.displayName)

        assertEquals(34.1, bySym["USDTRY=X"]!!.dayLow!!, 0.0001)
        assertEquals(35.2, bySym["USDTRY=X"]!!.dayHigh!!, 0.0001)

        val expectedGram = (2650.0 * 35.0) / 31.1034768
        val expectedPrevGram = (2600.0 * 34.0) / 31.1034768
        val expectedGramPct = ((expectedGram - expectedPrevGram) / expectedPrevGram) * 100.0

        val gram = bySym["GRAM_ALTIN"]!!
        assertEquals(expectedGram, gram.price, 0.0001)
        assertEquals(expectedGramPct, gram.changePercent, 0.0001)
        assertEquals("TRY", gram.currency)
        assertFalse(gram.isMarketClosed)
        assertNotNull(gram.dayLow)
        assertNotNull(gram.dayHigh)

        // XU100 is down -1.5%
        assertEquals(-1.5, bySym["XU100.IS"]!!.changePercent, 0.0001)
    }

    @Test
    fun cacheHitWithin5Minutes_doesNotRefetch() = runBlocking {
        installDefaultDispatcher()
        val first = client.fetchQuotes(listOf("USDTRY=X"))
        assertTrue(first is MarketResult.Success)
        assertEquals(1, server.requestCount)

        now += 4 * 60 * 1000L
        val second = client.fetchQuotes(listOf("USDTRY=X"))
        assertTrue(second is MarketResult.Success)
        assertTrue((second as MarketResult.Success).fromCache)
        assertFalse(second.isStale)
        assertEquals(1, server.requestCount)

        now += 60 * 1000L // exact 5 min expiry on open weekday
        val third = client.fetchQuotes(listOf("USDTRY=X"))
        assertTrue(third is MarketResult.Success)
        assertFalse((third as MarketResult.Success).fromCache)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun offHours_skipsClosedMarketRefreshWhenCacheExists() = runBlocking {
        installDefaultDispatcher()
        // Populate cache while weekday open
        val initial = client.fetchQuotes(listOf("USDTRY=X", "BTC-USD"))
        assertTrue(initial is MarketResult.Success)
        assertEquals(2, server.requestCount)

        // Advance to Saturday (USDTRY=X closed, BTC-USD open)
        now = weekendClosedMs
        val weekend = client.fetchQuotes(listOf("USDTRY=X", "BTC-USD"), forceRefresh = false)
        assertTrue(weekend is MarketResult.Success)
        val quotes = (weekend as MarketResult.Success).quotes.associateBy { it.symbol }
        assertTrue("USDTRY should be marked closed on Saturday", quotes["USDTRY=X"]!!.isMarketClosed)
        assertFalse("BTC-USD should stay open 24/7", quotes["BTC-USD"]!!.isMarketClosed)
        // Only BTC-USD should have been re-fetched (2 + 1 = 3 total requests)
        assertEquals(3, server.requestCount)
    }

    @Test
    fun offHours_allClosedWithCache_makesZeroNetworkCalls() = runBlocking {
        installDefaultDispatcher()
        client.fetchQuotes(listOf("XU100.IS"))
        assertEquals(1, server.requestCount)

        now = weekendClosedMs
        val res = client.fetchQuotes(listOf("XU100.IS"), forceRefresh = false)
        assertTrue(res is MarketResult.Success)
        val success = res as MarketResult.Success
        assertTrue(success.fromCache)
        assertTrue(success.quotes.first().isMarketClosed)
        assertEquals("Closed market with cache must skip network", 1, server.requestCount)
    }

    @Test
    fun fetchQuoteHistory_computesDerivedGramAltinSeries() = runBlocking {
        installDefaultDispatcher()
        val res = client.fetchQuoteHistory(MarketClient.SYMBOL_GRAM_ALTIN)
        assertTrue("Expected Success, got $res", res is ApiResult.Success)
        val hist = (res as ApiResult.Success).data
        assertEquals(3, hist.points.size)
        assertEquals(((2600.0 * 34.0) / 31.1034768).toFloat(), hist.points[0], 0.05f)
        assertEquals(((2650.0 * 35.0) / 31.1034768).toFloat(), hist.points[2], 0.05f)
        assertNotNull(hist.dayLow)
        assertNotNull(hist.dayHigh)
    }

    @Test
    fun fetchQuoteHistory_directSymbol_returnsSeriesAndDayRange() = runBlocking {
        installDefaultDispatcher()
        val res = client.fetchQuoteHistory("btc-usd")
        assertTrue("Expected Success, got $res", res is ApiResult.Success)
        val hist = (res as ApiResult.Success).data
        assertEquals("BTC-USD", hist.symbol)
        assertEquals(listOf(91000f, 93000f, 95000f), hist.points)
        assertEquals(90500.0, hist.dayLow!!, 0.0001)
        assertEquals(95500.0, hist.dayHigh!!, 0.0001)
        assertEquals(now, hist.updatedAtMs)
    }

    @Test
    fun fetchQuoteHistory_missingMeta_fallsBackToClosesMinMax() = runBlocking {
        val bodyWithoutMeta = """
            {
              "chart": {
                "result": [
                  {
                    "timestamp": [100, 200, 300],
                    "indicators": {
                      "quote": [{"close": [91000.0, 95000.0, 92000.0]}]
                    }
                  }
                ],
                "error": null
              }
            }
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(200).setBody(bodyWithoutMeta))
        val res = client.fetchQuoteHistory("BTC-USD")
        assertTrue("Expected Success, got $res", res is ApiResult.Success)
        val hist = (res as ApiResult.Success).data
        assertEquals(91000.0, hist.dayLow!!, 0.0001)
        assertEquals(95000.0, hist.dayHigh!!, 0.0001)
    }

    @Test
    fun fetchQuoteHistory_httpError_returnsApiErrorWithStatusCode() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(500).setBody("server down"))
        val res = client.fetchQuoteHistory("BTC-USD")
        assertTrue("Expected Error, got $res", res is ApiResult.Error)
        val err = res as ApiResult.Error
        assertEquals(500, err.code)
        assertTrue("Expected HTTP 500 in message, got: ${err.message}", err.message.contains("HTTP 500"))
    }

    @Test
    fun fetchQuoteHistory_invalidJson_returnsParseErrorWithPrefix() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("not valid json"))
        val res = client.fetchQuoteHistory("BTC-USD")
        assertTrue("Expected Error, got $res", res is ApiResult.Error)
        val err = res as ApiResult.Error
        assertEquals(200, err.code)
        assertTrue(
            "Expected history parse error prefix, got: ${err.message}",
            err.message.startsWith("Geçmiş verisi çözümlenemedi (BTC-USD):")
        )
    }

    @Test
    fun fetchQuoteHistory_chartError_returnsApiErrorWithDescription() = runBlocking {
        val chartErrorBody = """
            {
              "chart": {
                "result": null,
                "error": {
                  "code": "Not Found",
                  "description": "No data found for symbol"
                }
              }
            }
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(200).setBody(chartErrorBody))
        val res = client.fetchQuoteHistory("BTC-USD")
        assertTrue("Expected Error, got $res", res is ApiResult.Error)
        val err = res as ApiResult.Error
        assertEquals(200, err.code)
        assertTrue(
            "Expected history parse error prefix, got: ${err.message}",
            err.message.startsWith("Geçmiş verisi çözümlenemedi (BTC-USD):")
        )
        assertTrue(
            "Expected Yahoo error description, got: ${err.message}",
            err.message.contains("No data found for symbol")
        )
    }

    @Test
    fun fetchQuoteHistory_offline_returnsOffline() = runBlocking {
        server.shutdown()
        val res = client.fetchQuoteHistory("BTC-USD")
        assertTrue("Expected Offline, got $res", res is ApiResult.Offline)
    }

    @Test
    fun offlineWithCache_returnsStaleRealQuotes() = runBlocking {
        installDefaultDispatcher()
        client.fetchQuotes(listOf("USDTRY=X"))
        server.shutdown()

        val result = client.fetchQuotes(listOf("USDTRY=X"), forceRefresh = true)
        assertTrue(result is MarketResult.Success)
        val success = result as MarketResult.Success
        assertTrue(success.fromCache)
        assertTrue(success.isStale)
        assertEquals(35.0, success.quotes.first().price, 0.0001)
    }

    @Test
    fun offlineWithoutCache_returnsOfflineNoMockData() = runBlocking {
        server.shutdown()
        val result = client.fetchQuotes(listOf("USDTRY=X"))
        assertTrue("Expected Offline, got $result", result is MarketResult.Offline)
    }

    @Test
    fun httpErrorWithoutCache_returnsError() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(500).setBody("server down"))
        val result = client.fetchQuotes(listOf("USDTRY=X"))
        assertTrue("Expected Error, got $result", result is MarketResult.Error)
    }

    @Test
    fun parseWatchlist_supportsJsonCommaAndFallback() {
        assertEquals(MarketClient.DEFAULT_WATCHLIST, MarketClient.parseWatchlist(""))
        assertEquals(MarketClient.DEFAULT_WATCHLIST, MarketClient.parseWatchlist("[]"))
        assertEquals(
            listOf("USDTRY=X", "THYAO.IS", "GRAM_ALTIN"),
            MarketClient.parseWatchlist("usdtry=x, THYAO.IS , gram_altin, THYAO.IS")
        )
        assertEquals(
            listOf("BTC-USD", "ETH-USD"),
            MarketClient.parseWatchlist("""["BTC-USD","eth-usd"]""")
        )
    }
}
