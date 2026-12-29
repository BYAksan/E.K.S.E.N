package com.vision.kiosk.data

import com.vision.kiosk.model.MarketQuote
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/** Piyasa/borsa çağrısı sonucu. Asla sahte/demo veri üretmez. */
sealed class MarketResult {
    data class Success(
        val quotes: List<MarketQuote>,
        val updatedAtMs: Long,
        val fromCache: Boolean = false,
        val isStale: Boolean = false
    ) : MarketResult()

    data class Offline(val reason: String) : MarketResult()
    data class Error(val message: String) : MarketResult()
}

/** 5 günlük / 1 saatlik grafik detayı (sparkline + gün içi en düşük/yüksek). */
data class QuoteHistory(
    val symbol: String,
    val points: List<Float>,
    val dayLow: Double?,
    val dayHigh: Double?,
    val updatedAtMs: Long
)

/**
 * API anahtarsız Yahoo Finance v8 chart istemcisi.
 * - Paralel HTTP çekimi (`async`/`awaitAll`).
 * - 5 dakikalık yerel önbellek ve `MarketHours` kapalı-piyasa koruma (USB güç tasarrufu).
 * - `GRAM_ALTIN` sembolü `GC=F` ve `USDTRY=X` üzerinden `(gcPrice * usdTryPrice) / 31.1034768`
 *   formülüyle türetilir.
 */
class MarketClient(
    private val client: OkHttpClient = defaultHttpClient(),
    private val cache: MarketCache,
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val clockMillis: () -> Long = { System.currentTimeMillis() }
) {

    private data class RawChartQuote(
        val symbol: String,
        val price: Double,
        val previousClose: Double,
        val currency: String,
        val dayLow: Double?,
        val dayHigh: Double?
    )

    private data class RawHistorySeries(
        val timestamps: List<Long>,
        val closes: List<Double>,
        val dayLow: Double?,
        val dayHigh: Double?
    )

    suspend fun fetchQuotes(
        symbols: List<String> = DEFAULT_WATCHLIST,
        forceRefresh: Boolean = false
    ): MarketResult = withContext(Dispatchers.IO) {
        val watchlist = normalizeWatchlist(symbols)
        val now = clockMillis()
        val cached = cache.load()
        val cachedTs = cache.loadTimestamp()
        val cachedBySym = cached.orEmpty().associateBy { it.symbol.uppercase(Locale.ROOT) }
        val cacheMatchesWatchlist = !cached.isNullOrEmpty() &&
            cached.map { it.symbol.uppercase(Locale.ROOT) } == watchlist
        val cacheIsFresh = cacheMatchesWatchlist && now - cachedTs in 0..<CACHE_TTL_MS

        if (!forceRefresh && cacheIsFresh) {
            val annotated = cached!!.map { q ->
                q.copy(isMarketClosed = !MarketHours.isMarketOpen(q.symbol, now))
            }
            return@withContext MarketResult.Success(
                quotes = annotated,
                updatedAtMs = cachedTs,
                fromCache = true,
                isStale = false
            )
        }

        // Kapalı piyasaları (önbellekte gerçek verisi varsa) otomatik yenilemede atla.
        val symbolsToFetch = mutableListOf<String>()
        for (sym in watchlist) {
            val open = MarketHours.isMarketOpen(sym, now)
            val hasCached = cachedBySym.containsKey(sym)
            if (forceRefresh || open || !hasCached) {
                symbolsToFetch.add(sym)
            }
        }

        if (!forceRefresh && symbolsToFetch.isEmpty() && cacheMatchesWatchlist) {
            val closedQuotes = cached!!.map { q ->
                q.copy(isMarketClosed = !MarketHours.isMarketOpen(q.symbol, now))
            }
            return@withContext MarketResult.Success(
                quotes = closedQuotes,
                updatedAtMs = cachedTs,
                fromCache = true,
                isStale = false
            )
        }

        // Gerekli Yahoo sembollerini tekilleştir (GRAM_ALTIN -> GC=F + USDTRY=X).
        val requiredYahooSymbols = linkedSetOf<String>()
        for (sym in symbolsToFetch) {
            if (sym == SYMBOL_GRAM_ALTIN) {
                requiredYahooSymbols.add(SYMBOL_GOLD_OZ)
                requiredYahooSymbols.add(SYMBOL_USDTRY)
            } else {
                requiredYahooSymbols.add(sym)
            }
        }

        val fetchPairs = coroutineScope {
            requiredYahooSymbols.map { yahooSym ->
                async { yahooSym to fetchSingleChart(yahooSym) }
            }.awaitAll()
        }

        val rawQuotes = mutableMapOf<String, RawChartQuote>()
        var sawIoFailure = false
        var lastError: String? = null

        for ((yahooSym, res) in fetchPairs) {
            when (res) {
                is SingleFetchResult.Ok -> rawQuotes[yahooSym] = res.quote
                is SingleFetchResult.IoFail -> {
                    sawIoFailure = true
                    lastError = res.reason
                }
                is SingleFetchResult.HttpFail -> {
                    lastError = res.reason
                }
            }
        }

        val quotes = mutableListOf<MarketQuote>()
        var fetchedAnyFresh = false
        for (sym in watchlist) {
            val isClosed = !MarketHours.isMarketOpen(sym, now)
            val freshQuote = buildQuoteFromRaw(sym, rawQuotes, now, isClosed)
            if (freshQuote != null) {
                quotes.add(freshQuote)
                fetchedAnyFresh = true
            } else {
                val cachedQuote = cachedBySym[sym]
                if (cachedQuote != null) {
                    quotes.add(cachedQuote.copy(isMarketClosed = isClosed))
                }
            }
        }

        if (fetchedAnyFresh && quotes.isNotEmpty()) {
            cache.save(quotes, now)
            return@withContext MarketResult.Success(
                quotes = quotes,
                updatedAtMs = now,
                fromCache = false,
                isStale = false
            )
        }

        // Tüm yeni istekler başarısızsa yalnızca varsa önbellekteki gerçek veriyi döndür.
        if (!cached.isNullOrEmpty()) {
            return@withContext MarketResult.Success(
                quotes = cached.map { it.copy(isMarketClosed = !MarketHours.isMarketOpen(it.symbol, now)) },
                updatedAtMs = cachedTs,
                fromCache = true,
                isStale = true
            )
        }

        val reason = lastError ?: "Piyasa verisi alınamadı."
        if (sawIoFailure) {
            MarketResult.Offline(reason)
        } else {
            MarketResult.Error(reason)
        }
    }

    /** Detay penceresi için 5 günlük / 1 saatlik fiyat geçmişi çeker. */
    suspend fun fetchQuoteHistory(symbol: String): ApiResult<QuoteHistory> = withContext(Dispatchers.IO) {
        val sym = symbol.trim().uppercase(Locale.ROOT)
        val now = clockMillis()

        if (sym == SYMBOL_GRAM_ALTIN) {
            val (gcRes, usdRes) = coroutineScope {
                val gcJob = async { fetchSingleHistory(SYMBOL_GOLD_OZ) }
                val usdJob = async { fetchSingleHistory(SYMBOL_USDTRY) }
                gcJob.await() to usdJob.await()
            }
            val gc = when (gcRes) {
                is HistoryFetchResult.Ok -> gcRes.series
                is HistoryFetchResult.IoFail -> return@withContext ApiResult.Offline(gcRes.reason)
                is HistoryFetchResult.HttpFail -> return@withContext ApiResult.Error(gcRes.code, gcRes.reason)
            }
            val usd = when (usdRes) {
                is HistoryFetchResult.Ok -> usdRes.series
                is HistoryFetchResult.IoFail -> return@withContext ApiResult.Offline(usdRes.reason)
                is HistoryFetchResult.HttpFail -> return@withContext ApiResult.Error(usdRes.code, usdRes.reason)
            }
            val gramPoints = alignGramGoldSeries(gc, usd)
            if (gramPoints.isEmpty()) {
                return@withContext ApiResult.Error(200, "Gram Altın geçmiş verisi bulunamadı.")
            }
            val derivedDayLow = if (gc.dayLow != null && usd.dayLow != null) {
                (gc.dayLow * usd.dayLow) / TROY_OUNCE_GRAMS
            } else {
                gramPoints.minOrNull()?.toDouble()
            }
            val derivedDayHigh = if (gc.dayHigh != null && usd.dayHigh != null) {
                (gc.dayHigh * usd.dayHigh) / TROY_OUNCE_GRAMS
            } else {
                gramPoints.maxOrNull()?.toDouble()
            }
            return@withContext ApiResult.Success(
                QuoteHistory(
                    symbol = sym,
                    points = gramPoints,
                    dayLow = derivedDayLow,
                    dayHigh = derivedDayHigh,
                    updatedAtMs = now
                )
            )
        }

        when (val res = fetchSingleHistory(sym)) {
            is HistoryFetchResult.Ok -> {
                val pts = res.series.closes.map { it.toFloat() }
                if (pts.isEmpty()) {
                    ApiResult.Error(200, "Grafik verisi bulunamadı.")
                } else {
                    ApiResult.Success(
                        QuoteHistory(
                            symbol = sym,
                            points = pts,
                            dayLow = res.series.dayLow ?: res.series.closes.minOrNull(),
                            dayHigh = res.series.dayHigh ?: res.series.closes.maxOrNull(),
                            updatedAtMs = now
                        )
                    )
                }
            }
            is HistoryFetchResult.IoFail -> ApiResult.Offline(res.reason)
            is HistoryFetchResult.HttpFail -> ApiResult.Error(res.code, res.reason)
        }
    }

    private fun buildQuoteFromRaw(
        sym: String,
        rawQuotes: Map<String, RawChartQuote>,
        now: Long,
        isClosed: Boolean
    ): MarketQuote? {
        if (sym == SYMBOL_GRAM_ALTIN) {
            val gc = rawQuotes[SYMBOL_GOLD_OZ] ?: return null
            val usdTry = rawQuotes[SYMBOL_USDTRY] ?: return null
            val gramPrice = (gc.price * usdTry.price) / TROY_OUNCE_GRAMS
            val prevGram = (gc.previousClose * usdTry.previousClose) / TROY_OUNCE_GRAMS
            val dayLow = if (gc.dayLow != null && usdTry.dayLow != null) {
                (gc.dayLow * usdTry.dayLow) / TROY_OUNCE_GRAMS
            } else {
                null
            }
            val dayHigh = if (gc.dayHigh != null && usdTry.dayHigh != null) {
                (gc.dayHigh * usdTry.dayHigh) / TROY_OUNCE_GRAMS
            } else {
                null
            }
            return MarketQuote(
                symbol = SYMBOL_GRAM_ALTIN,
                displayName = displayNameFor(SYMBOL_GRAM_ALTIN),
                price = gramPrice,
                changePercent = computeChangePercent(gramPrice, prevGram),
                currency = "TRY",
                updatedAtMs = now,
                isMarketClosed = isClosed,
                dayLow = dayLow,
                dayHigh = dayHigh
            )
        }
        val raw = rawQuotes[sym] ?: return null
        return MarketQuote(
            symbol = sym,
            displayName = displayNameFor(sym),
            price = raw.price,
            changePercent = computeChangePercent(raw.price, raw.previousClose),
            currency = currencyFor(sym, raw.currency),
            updatedAtMs = now,
            isMarketClosed = isClosed,
            dayLow = raw.dayLow,
            dayHigh = raw.dayHigh
        )
    }

    private fun alignGramGoldSeries(gc: RawHistorySeries, usd: RawHistorySeries): List<Float> {
        if (gc.closes.isEmpty() || usd.closes.isEmpty()) return emptyList()
        val out = mutableListOf<Float>()
        val fallbackUsd = usd.closes.last()
        val hasTimestamps = gc.timestamps.size == gc.closes.size &&
            usd.timestamps.size == usd.closes.size &&
            gc.timestamps.isNotEmpty() && usd.timestamps.isNotEmpty()

        for (i in gc.closes.indices) {
            val usdRate = if (hasTimestamps) {
                val ts = gc.timestamps[i]
                findNearestRate(ts, usd.timestamps, usd.closes) ?: fallbackUsd
            } else {
                val idx = (i.toDouble() / gc.closes.size * usd.closes.size)
                    .toInt()
                    .coerceIn(0, usd.closes.lastIndex)
                usd.closes[idx]
            }
            val gram = (gc.closes[i] * usdRate) / TROY_OUNCE_GRAMS
            if (!gram.isNaN() && gram > 0.0) {
                out.add(gram.toFloat())
            }
        }
        return out
    }

    private fun findNearestRate(targetTs: Long, timestamps: List<Long>, rates: List<Double>): Double? {
        var bestIdx = -1
        var bestDiff = Long.MAX_VALUE
        for (i in timestamps.indices) {
            val diff = abs(timestamps[i] - targetTs)
            if (diff < bestDiff) {
                bestDiff = diff
                bestIdx = i
            }
        }
        return if (bestIdx in rates.indices) rates[bestIdx] else null
    }

    private sealed class SingleFetchResult {
        data class Ok(val quote: RawChartQuote) : SingleFetchResult()
        data class IoFail(val reason: String) : SingleFetchResult()
        data class HttpFail(val reason: String) : SingleFetchResult()
    }

    private sealed class HistoryFetchResult {
        data class Ok(val series: RawHistorySeries) : HistoryFetchResult()
        data class IoFail(val reason: String) : HistoryFetchResult()
        data class HttpFail(val code: Int, val reason: String) : HistoryFetchResult()
    }

    private fun fetchSingleChart(symbol: String): SingleFetchResult {
        val encoded = URLEncoder.encode(symbol, "UTF-8")
        val url = "${baseUrl.trim().trimEnd('/')}/v8/finance/chart/$encoded?interval=1d&range=2d"
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("User-Agent", "Mozilla/5.0 (compatible; VisionKiosk/2.1)")
            .get()
            .build()

        return try {
            client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    return@use SingleFetchResult.HttpFail(
                        "HTTP ${response.code} ($symbol): ${response.message.ifBlank { "istek hatası" }}"
                    )
                }
                try {
                    SingleFetchResult.Ok(parseChartJson(symbol, body))
                } catch (e: Exception) {
                    SingleFetchResult.HttpFail(
                        "Yanıt çözümlenemedi ($symbol): ${e.message ?: "geçersiz JSON"}"
                    )
                }
            }
        } catch (e: IOException) {
            SingleFetchResult.IoFail("Ağ hatası ($symbol): ${e.message ?: e.javaClass.simpleName}")
        } catch (e: Exception) {
            SingleFetchResult.IoFail("İstek hatası ($symbol): ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun fetchSingleHistory(symbol: String): HistoryFetchResult {
        val encoded = URLEncoder.encode(symbol, "UTF-8")
        val url = "${baseUrl.trim().trimEnd('/')}/v8/finance/chart/$encoded?interval=1h&range=5d"
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("User-Agent", "Mozilla/5.0 (compatible; VisionKiosk/2.1)")
            .get()
            .build()

        return try {
            client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    return@use HistoryFetchResult.HttpFail(
                        response.code,
                        "HTTP ${response.code} ($symbol): ${response.message.ifBlank { "istek hatası" }}"
                    )
                }
                try {
                    HistoryFetchResult.Ok(parseHistoryJson(body))
                } catch (e: Exception) {
                    HistoryFetchResult.HttpFail(
                        response.code,
                        "Geçmiş verisi çözümlenemedi ($symbol): ${e.message ?: "geçersiz JSON"}"
                    )
                }
            }
        } catch (e: IOException) {
            HistoryFetchResult.IoFail("Ağ hatası ($symbol): ${e.message ?: e.javaClass.simpleName}")
        } catch (e: Exception) {
            HistoryFetchResult.IoFail("İstek hatası ($symbol): ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun parseChartJson(symbol: String, body: String): RawChartQuote {
        val root = JSONObject(body)
        val chart = root.getJSONObject("chart")
        val err = chart.optJSONObject("error")
        if (err != null) {
            throw IllegalArgumentException(err.optString("description", "Yahoo Finance hatası"))
        }
        val results = chart.getJSONArray("result")
        if (results.length() == 0) {
            throw IllegalArgumentException("Boş chart sonucu")
        }
        val item = results.getJSONObject(0)
        val meta = item.getJSONObject("meta")
        val currency = meta.optString("currency", "")

        var price = meta.optDouble("regularMarketPrice", Double.NaN)
        var prevClose = meta.optDouble("chartPreviousClose", Double.NaN)
        if (prevClose.isNaN() || prevClose <= 0.0) {
            prevClose = meta.optDouble("previousClose", Double.NaN)
        }

        val quoteObj = item.optJSONObject("indicators")
            ?.optJSONArray("quote")
            ?.optJSONObject(0)
        val closes = quoteObj?.optJSONArray("close")?.let { extractValidNumbers(it) }.orEmpty()
        val lows = quoteObj?.optJSONArray("low")?.let { extractValidNumbers(it) }.orEmpty()
        val highs = quoteObj?.optJSONArray("high")?.let { extractValidNumbers(it) }.orEmpty()

        val dayLow = meta.optDouble("regularMarketDayLow", Double.NaN)
            .takeIf { !it.isNaN() && it > 0.0 }
            ?: lows.lastOrNull()
        val dayHigh = meta.optDouble("regularMarketDayHigh", Double.NaN)
            .takeIf { !it.isNaN() && it > 0.0 }
            ?: highs.lastOrNull()

        if (price.isNaN() && closes.isNotEmpty()) {
            price = closes.last()
        }
        if ((prevClose.isNaN() || prevClose <= 0.0) && closes.size >= 2) {
            prevClose = closes[closes.size - 2]
        }
        if (price.isNaN()) {
            throw IllegalArgumentException("Fiyat alanı bulunamadı")
        }
        if (prevClose.isNaN() || prevClose <= 0.0) {
            prevClose = price
        }

        return RawChartQuote(
            symbol = symbol,
            price = price,
            previousClose = prevClose,
            currency = currency,
            dayLow = dayLow,
            dayHigh = dayHigh
        )
    }

    private fun parseHistoryJson(body: String): RawHistorySeries {
        val root = JSONObject(body)
        val chart = root.getJSONObject("chart")
        val err = chart.optJSONObject("error")
        if (err != null) {
            throw IllegalArgumentException(err.optString("description", "Yahoo Finance hatası"))
        }
        val results = chart.getJSONArray("result")
        if (results.length() == 0) {
            throw IllegalArgumentException("Boş chart sonucu")
        }
        val item = results.getJSONObject(0)
        val meta = item.optJSONObject("meta")
        val tsArr = item.optJSONArray("timestamp")
        val quoteObj = item.optJSONObject("indicators")
            ?.optJSONArray("quote")
            ?.optJSONObject(0)
        val closeArr = quoteObj?.optJSONArray("close")

        val timestamps = mutableListOf<Long>()
        val closes = mutableListOf<Double>()
        if (closeArr != null) {
            for (i in 0 until closeArr.length()) {
                if (!closeArr.isNull(i)) {
                    val v = closeArr.optDouble(i, Double.NaN)
                    if (!v.isNaN() && v > 0.0) {
                        closes.add(v)
                        if (tsArr != null && i < tsArr.length() && !tsArr.isNull(i)) {
                            timestamps.add(tsArr.optLong(i, 0L))
                        }
                    }
                }
            }
        }

        val dayLow = meta?.optDouble("regularMarketDayLow", Double.NaN)
            ?.takeIf { !it.isNaN() && it > 0.0 }
            ?: closes.minOrNull()
        val dayHigh = meta?.optDouble("regularMarketDayHigh", Double.NaN)
            ?.takeIf { !it.isNaN() && it > 0.0 }
            ?: closes.maxOrNull()

        return RawHistorySeries(
            timestamps = timestamps,
            closes = closes,
            dayLow = dayLow,
            dayHigh = dayHigh
        )
    }

    private fun extractValidNumbers(arr: JSONArray): List<Double> {
        val out = mutableListOf<Double>()
        for (i in 0 until arr.length()) {
            if (!arr.isNull(i)) {
                val v = arr.optDouble(i, Double.NaN)
                if (!v.isNaN() && v > 0.0) out.add(v)
            }
        }
        return out
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://query1.finance.yahoo.com"
        const val CACHE_TTL_MS = 5L * 60L * 1000L // 300_000 ms
        const val TROY_OUNCE_GRAMS = 31.1034768
        const val SYMBOL_GRAM_ALTIN = "GRAM_ALTIN"
        const val SYMBOL_GOLD_OZ = "GC=F"
        const val SYMBOL_USDTRY = "USDTRY=X"

        val DEFAULT_WATCHLIST: List<String> = listOf(
            "XU100.IS",
            "XU030.IS",
            "BTC-USD",
            "ETH-USD"
        )

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .build()

        fun normalizeWatchlist(symbols: List<String>): List<String> {
            val cleaned = symbols
                .map { it.trim().uppercase(Locale.ROOT) }
                .filter { it.isNotEmpty() }
                .distinct()
            return cleaned.ifEmpty { DEFAULT_WATCHLIST }
        }

        /** JSON dizi (`["USDTRY=X",...]`) veya virgülle ayrılmış metni ayrıştırır. */
        fun parseWatchlist(raw: String?): List<String> {
            if (raw.isNullOrBlank()) return DEFAULT_WATCHLIST
            val trimmed = raw.trim()
            if (trimmed.startsWith("[")) {
                return try {
                    val arr = JSONArray(trimmed)
                    val list = (0 until arr.length()).mapNotNull { i ->
                        arr.optString(i, "").trim().takeIf { it.isNotEmpty() }
                    }
                    normalizeWatchlist(list)
                } catch (_: Exception) {
                    DEFAULT_WATCHLIST
                }
            }
            return normalizeWatchlist(trimmed.split(",", ";", "\n"))
        }

        fun computeChangePercent(currentPrice: Double, previousClose: Double): Double {
            if (previousClose <= 0.0 || currentPrice.isNaN() || previousClose.isNaN()) return 0.0
            return ((currentPrice - previousClose) / previousClose) * 100.0
        }

        fun displayNameFor(symbol: String): String = when (symbol.uppercase(Locale.ROOT)) {
            "USDTRY=X" -> "USD/TRY"
            "EURTRY=X" -> "EUR/TRY"
            "GBPTRY=X" -> "GBP/TRY"
            "GRAM_ALTIN" -> "Gram Altın"
            "XU100.IS" -> "BIST 100"
            "XU030.IS" -> "BIST 30"
            "BTC-USD" -> "Bitcoin"
            "ETH-USD" -> "Ethereum"
            "SOL-USD" -> "Solana"
            "XRP-USD" -> "XRP"
            "BNB-USD" -> "BNB"
            "AVAX-USD" -> "Avalanche"
            "GC=F" -> "Ons Altın"
            "SI=F" -> "Gümüş"
            else -> symbol.uppercase(Locale.ROOT)
                .removeSuffix(".IS")
                .removeSuffix("=X")
                .removeSuffix("-USD")
        }

        fun currencyFor(symbol: String, apiCurrency: String = ""): String =
            when (symbol.uppercase(Locale.ROOT)) {
                "GRAM_ALTIN", "USDTRY=X", "EURTRY=X", "GBPTRY=X", "XU100.IS", "XU030.IS" -> "TRY"
                "BTC-USD", "ETH-USD", "GC=F", "SI=F" -> "USD"
                else -> apiCurrency.uppercase(Locale.ROOT)
            }
    }
}
