package com.vision.kiosk.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

data class SymbolHit(val symbol: String, val name: String, val exchange: String)

/** Yahoo Finance araması; piyasa listesine yalnız kripto ve Borsa İstanbul eklenir. */
class SymbolSearch(private val http: OkHttpClient = MarketClient.defaultHttpClient()) {

    suspend fun search(query: String): ApiResult<List<SymbolHit>> = withContext(Dispatchers.IO) {
        val url = "${MarketClient.DEFAULT_BASE_URL}/v1/finance/search".toHttpUrl().newBuilder()
            .addQueryParameter("q", BistList.fold(query))
            .addQueryParameter("quotesCount", "20")
            .addQueryParameter("newsCount", "0")
            .build()
        try {
            http.newCall(Request.Builder().url(url).header("User-Agent", "Mozilla/5.0").build())
                .execute().use { response ->
                    if (!response.isSuccessful) {
                        ApiResult.Error(response.code, "Arama yanıt vermedi (${response.code}).")
                    } else {
                        ApiResult.Success(parse(response.body?.string().orEmpty()))
                    }
                }
        } catch (_: Exception) {
            ApiResult.Offline("Arama için internet bağlantısı gerekli.")
        }
    }

    companion object {
        internal fun parse(json: String): List<SymbolHit> {
            val quotes = try {
                JSONObject(json).optJSONArray("quotes")
            } catch (_: Exception) {
                null
            } ?: return emptyList()
            return (0 until quotes.length()).mapNotNull { i ->
                val item = quotes.optJSONObject(i) ?: return@mapNotNull null
                val symbol = item.optString("symbol", "").trim()
                val crypto = item.optString("quoteType") == "CRYPTOCURRENCY" && symbol.endsWith("-USD")
                if (!crypto && !symbol.endsWith(".IS")) return@mapNotNull null
                val name = item.optString("shortname", "").trim()
                    .ifEmpty { item.optString("longname", "").trim() }
                    .ifEmpty { symbol }
                    .replace(Regex("\\s+"), " ")
                    .removeSuffix(" USD")
                val exchange = if (crypto) "Kripto" else "Borsa İstanbul"
                SymbolHit(symbol.uppercase(java.util.Locale.ROOT), name, exchange)
            }
        }
    }
}
