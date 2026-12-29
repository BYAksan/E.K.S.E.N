package com.vision.kiosk.data

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.util.Locale

/**
 * `Europe/Istanbul` saat dilimine göre saf Kotlin piyasa açık/kapalı kontrolü.
 * Birim testlerde deterministik zaman enjeksiyonu için [epochMillis] parametresi alır.
 */
object MarketHours {

    private val ISTANBUL_ZONE: ZoneId = ZoneId.of("Europe/Istanbul")
    private val BIST_OPEN: LocalTime = LocalTime.of(10, 0)
    private val BIST_CLOSE: LocalTime = LocalTime.of(18, 15)

    /**
     * Verilen sembolün [epochMillis] anında işlem görüp görmediğini döner:
     * - Kripto (`-USD`, `-USDT`, `-EUR`): 7/24 açık.
     * - BIST (`.IS`): Pazartesi–Cuma `10:00–18:15` (Europe/Istanbul).
     * - Döviz & Altın (`USDTRY=X`, `EURTRY=X`, `GRAM_ALTIN`, `GC=F`, `*TRY=X`, `*=X`):
     *   Pazartesi `00:00` – Cuma `23:59` (hafta sonu kapalı).
     */
    fun isMarketOpen(symbol: String, epochMillis: Long = System.currentTimeMillis()): Boolean {
        val sym = symbol.trim().uppercase(Locale.ROOT)
        if (sym.isEmpty()) return false

        // Kripto piyasaları 7/24 açıktır.
        if (isCrypto(sym)) return true

        val zoned = Instant.ofEpochMilli(epochMillis).atZone(ISTANBUL_ZONE)
        val day = zoned.dayOfWeek
        val isWeekend = day == DayOfWeek.SATURDAY || day == DayOfWeek.SUNDAY
        if (isWeekend) return false

        if (isBist(sym)) {
            val time = zoned.toLocalTime()
            return !time.isBefore(BIST_OPEN) && !time.isAfter(BIST_CLOSE)
        }

        // FX, Altın ve diğer hafta içi enstrümanlar (Pzt 00:00 – Cum 23:59)
        return true
    }

    fun isCrypto(symbol: String): Boolean {
        val sym = symbol.trim().uppercase(Locale.ROOT)
        return sym.endsWith("-USD") || sym.endsWith("-USDT") || sym.endsWith("-EUR")
    }

    fun isBist(symbol: String): Boolean =
        symbol.trim().uppercase(Locale.ROOT).endsWith(".IS")
}
