package com.vision.kiosk.data

import com.vision.kiosk.model.MarketQuote
import org.json.JSONArray
import org.json.JSONObject

/**
 * Piyasa/borsa kotasyon önbelleği arayüzü.
 * Testlerde bellek içi sahte cache enjekte edilir; üretimde [PrefsMarketCache] kullanılır.
 */
interface MarketCache {
    fun load(): List<MarketQuote>?
    fun loadTimestamp(): Long
    fun save(quotes: List<MarketQuote>, timestampMs: Long)
}

/** Önbelleği `VisionPrefs` içinde JSON olarak saklar; bozuk veri karşısında çökmez. */
class PrefsMarketCache(private val prefs: VisionPrefs) : MarketCache {

    override fun load(): List<MarketQuote>? {
        val raw = prefs.cachedMarketJson ?: return null
        if (raw.isBlank()) return null
        return try {
            val arr = JSONArray(raw)
            val result = mutableListOf<MarketQuote>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val symbol = o.optString("symbol", "").trim()
                if (symbol.isEmpty()) continue
                val price = o.optDouble("price", Double.NaN)
                val change = o.optDouble("changePercent", 0.0)
                if (price.isNaN()) continue
                result.add(
                    MarketQuote(
                        symbol = symbol,
                        displayName = o.optString("displayName", symbol),
                        price = price,
                        changePercent = if (change.isNaN()) 0.0 else change,
                        currency = o.optString("currency", ""),
                        updatedAtMs = o.optLong("updatedAtMs", 0L)
                    )
                )
            }
            if (result.isEmpty()) null else result
        } catch (_: Exception) {
            null
        }
    }

    override fun loadTimestamp(): Long = prefs.cachedMarketTimestamp

    override fun save(quotes: List<MarketQuote>, timestampMs: Long) {
        val arr = JSONArray()
        for (q in quotes) {
            arr.put(
                JSONObject()
                    .put("symbol", q.symbol)
                    .put("displayName", q.displayName)
                    .put("price", q.price)
                    .put("changePercent", q.changePercent)
                    .put("currency", q.currency)
                    .put("updatedAtMs", q.updatedAtMs)
            )
        }
        prefs.cachedMarketJson = arr.toString()
        prefs.cachedMarketTimestamp = timestampMs
    }
}
