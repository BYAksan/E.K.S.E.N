package com.vision.kiosk

import com.vision.kiosk.data.MarketHours
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class MarketHoursTest {

    private val istanbul = ZoneId.of("Europe/Istanbul")

    private fun istMs(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
        ZonedDateTime.of(year, month, day, hour, minute, 0, 0, istanbul).toInstant().toEpochMilli()

    @Test
    fun bist_openOnlyWeekdays1000To1815Istanbul() {
        // 2026-12-21 is Monday
        assertFalse(MarketHours.isMarketOpen("XU100.IS", istMs(2026, 12, 21, 9, 59)))
        assertTrue(MarketHours.isMarketOpen("XU100.IS", istMs(2026, 12, 21, 10, 0)))
        assertTrue(MarketHours.isMarketOpen("THYAO.IS", istMs(2026, 12, 21, 14, 30)))
        assertTrue(MarketHours.isMarketOpen("XU100.IS", istMs(2026, 12, 21, 18, 15)))
        assertFalse(MarketHours.isMarketOpen("XU100.IS", istMs(2026, 12, 21, 18, 16)))

        // Saturday & Sunday closed even at midday
        assertFalse(MarketHours.isMarketOpen("XU100.IS", istMs(2026, 12, 26, 12, 0)))
        assertFalse(MarketHours.isMarketOpen("XU100.IS", istMs(2026, 12, 27, 12, 0)))
    }

    @Test
    fun fxAndGold_openMon0000ToFri2359_closedWeekends() {
        // Monday 00:00 open, Friday 23:59 open
        assertTrue(MarketHours.isMarketOpen("USDTRY=X", istMs(2026, 12, 21, 0, 0)))
        assertTrue(MarketHours.isMarketOpen("EURTRY=X", istMs(2026, 12, 23, 3, 15)))
        assertTrue(MarketHours.isMarketOpen("GRAM_ALTIN", istMs(2026, 12, 25, 23, 59)))
        assertTrue(MarketHours.isMarketOpen("GC=F", istMs(2026, 12, 25, 19, 0)))

        // Saturday 00:00 & Sunday 23:59 closed
        assertFalse(MarketHours.isMarketOpen("USDTRY=X", istMs(2026, 12, 26, 0, 0)))
        assertFalse(MarketHours.isMarketOpen("GRAM_ALTIN", istMs(2026, 12, 26, 15, 0)))
        assertFalse(MarketHours.isMarketOpen("EURTRY=X", istMs(2026, 12, 27, 23, 59)))
    }

    @Test
    fun crypto_open24x7() {
        assertTrue(MarketHours.isMarketOpen("BTC-USD", istMs(2026, 12, 26, 3, 0)))
        assertTrue(MarketHours.isMarketOpen("ETH-USD", istMs(2026, 12, 27, 22, 45)))
        assertTrue(MarketHours.isMarketOpen("BTC-EUR", istMs(2026, 12, 27, 12, 0)))
    }
}
