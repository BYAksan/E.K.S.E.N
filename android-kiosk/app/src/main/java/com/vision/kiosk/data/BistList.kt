package com.vision.kiosk.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.util.Locale

/**
 * Borsa İstanbul'daki bütün hisse ve fonlar. Yahoo araması yarım yazılan kodda ve Türkçe
 * harflerde (İ) sonuç vermediği için arama cihazdaki bu listede yapılır. Liste uygulamayla
 * gelir (`assets/bist.tsv`), haftada bir TradingView tarayıcısından yenilenir.
 */
class BistList(context: Context, private val http: OkHttpClient = MarketClient.defaultHttpClient()) {

    private val assets = context.applicationContext.assets
    private val cacheFile = File(context.applicationContext.filesDir, "bist.tsv")
    private var entries: List<SymbolHit>? = null

    suspend fun search(query: String): List<SymbolHit> = withContext(Dispatchers.IO) {
        refreshIfOld()
        val all = entries ?: parse(
            if (cacheFile.exists()) cacheFile.readText()
            else assets.open("bist.tsv").bufferedReader().use { it.readText() }
        ).also { entries = it }
        rank(all, query)
    }

    private fun refreshIfOld() {
        if (System.currentTimeMillis() - cacheFile.lastModified() < REFRESH_MS) return
        try {
            val request = Request.Builder().url(SCAN_URL).header("User-Agent", "Mozilla/5.0")
                .post(SCAN_BODY.toRequestBody("application/json".toMediaType()))
                .build()
            http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return
                val tsv = fromScan(response.body?.string().orEmpty())
                // Yarım ya da boş yanıt eldeki listeyi bozmasın.
                if (tsv.lineSequence().count() < MIN_ROWS) return
                cacheFile.writeText(tsv)
                entries = null
            }
        } catch (_: Exception) {
            // Çevrimdışıyken gömülü ya da eski liste kullanılır.
        }
    }

    companion object {
        private const val SCAN_URL = "https://scanner.tradingview.com/turkey/scan"
        private const val SCAN_BODY = """{"columns":["name","description"],"range":[0,3000]}"""
        private const val REFRESH_MS = 7L * 24 * 60 * 60 * 1000
        private const val MIN_ROWS = 400
        private const val LIMIT = 30

        /** Fiyatı Yahoo'da bulunmayan kodlar; eklenirse satır boş kalır. */
        private val NO_QUOTE = setOf("ALTIN", "DMLKT")

        /** Büyük/küçük ve Türkçe harf farkını siler: "İeyho", "IEYHO" ve "ıeyho" aynıdır. */
        fun fold(text: String): String = text.trim()
            .replace('İ', 'i').replace('I', 'i').replace('ı', 'i')
            .lowercase(Locale.ROOT)
            .replace('ş', 's').replace('ğ', 'g').replace('ü', 'u').replace('ö', 'o').replace('ç', 'c')

        internal fun fromScan(json: String): String {
            val data = JSONObject(json).getJSONArray("data")
            return (0 until data.length()).mapNotNull { i ->
                val row = data.getJSONObject(i).getJSONArray("d")
                val code = row.getString(0).trim()
                if (code.isEmpty() || code in NO_QUOTE) null
                else "$code\t${row.optString(1).replace(Regex("\\s+"), " ").trim()}"
            }.sorted().joinToString("\n")
        }

        internal fun parse(tsv: String): List<SymbolHit> = tsv.lineSequence().mapNotNull { line ->
            val code = line.substringBefore('\t').trim()
            if (code.isEmpty()) return@mapNotNull null
            SymbolHit("$code.IS", line.substringAfter('\t', code).trim(), "Borsa İstanbul")
        }.toList()

        /** Önce kodu eşleşenler, sonra kodu böyle başlayanlar, sonra adı eşleşenler. */
        internal fun rank(all: List<SymbolHit>, query: String): List<SymbolHit> {
            val q = fold(query).removeSuffix(".is")
            if (q.isEmpty()) return emptyList()
            return all.mapNotNull { hit ->
                val code = fold(hit.symbol.removeSuffix(".IS"))
                val name = fold(hit.name)
                val score = when {
                    code == q -> 0
                    code.startsWith(q) -> 1
                    name.startsWith(q) || name.contains(" $q") -> 2
                    q.length >= 3 && (code.contains(q) || name.contains(q)) -> 3
                    else -> return@mapNotNull null
                }
                score to hit
            }.sortedBy { it.first }.take(LIMIT).map { it.second }
        }
    }
}
