package com.vision.kiosk.ui

import com.vision.kiosk.model.VisionTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class MirrorSceneCacheAndPosterTest {

    @Test
    fun usesFullscreenBitmap_isFalseForPosterAndTrueForOtherScenicThemes() {
        val scenic = VisionTheme.entries.filter { MirrorScene.has(it) }
        assertEquals(11, scenic.size)
        assertFalse(MirrorScene.usesFullscreenBitmap(VisionTheme.POSTER))

        val otherScenic = scenic.filter { it != VisionTheme.POSTER }
        assertEquals(10, otherScenic.size)
        for (theme in otherScenic) {
            assertTrue("Expected fullscreen bitmap for $theme", MirrorScene.usesFullscreenBitmap(theme))
        }

        val nonScenic = VisionTheme.entries.filter { !MirrorScene.has(it) }
        for (theme in nonScenic) {
            assertFalse("Expected no fullscreen bitmap for $theme", MirrorScene.usesFullscreenBitmap(theme))
        }
    }

    @Test
    fun previewCacheKey_includesDayOnlyForPosterAndClampsDimensions() {
        var dayCalls = 0
        val moonKey = MirrorScene.previewCacheKey(VisionTheme.MOON, 402, 240) {
            dayCalls++
            "20261231"
        }
        assertEquals("${VisionTheme.MOON.key}-402x240", moonKey)
        assertEquals(0, dayCalls)

        val posterDay1 = MirrorScene.previewCacheKey(VisionTheme.POSTER, 402, 240) {
            dayCalls++
            "20261231"
        }
        val posterDay1Again = MirrorScene.previewCacheKey(VisionTheme.POSTER, 402, 240) {
            "20261231"
        }
        val posterDay2 = MirrorScene.previewCacheKey(VisionTheme.POSTER, 402, 240) {
            "20270101"
        }
        assertEquals(1, dayCalls)
        assertEquals("${VisionTheme.POSTER.key}-402x240-20261231", posterDay1)
        assertEquals(posterDay1, posterDay1Again)
        assertNotEquals(posterDay1, posterDay2)

        assertEquals(
            "${VisionTheme.EMBER.key}-1x1",
            MirrorScene.previewCacheKey(VisionTheme.EMBER, 0, -10)
        )
    }

    @Test
    fun previewCacheBudget_holdsAllElevenScenicPreviewsWithinSixMegabytes() {
        val scenicCount = VisionTheme.entries.count { MirrorScene.has(it) }
        assertEquals(11, scenicCount)
        val previewBytes = 402 * 240 * 4
        val totalBytes = scenicCount * previewBytes
        assertTrue(
            "All 11 scenic 402x240 ARGB_8888 previews ($totalBytes B) must fit in cache (${MirrorScene.PREVIEW_CACHE_MAX_BYTES} B)",
            totalBytes <= MirrorScene.PREVIEW_CACHE_MAX_BYTES
        )
        assertEquals(6 * 1024 * 1024, MirrorScene.PREVIEW_CACHE_MAX_BYTES)
    }

    @Test
    fun posterDateCache_cachesWithinSameDayAndUpdatesAcrossMidnightAndYearBoundary() {
        val utc = TimeZone.getTimeZone("UTC")
        fun utcMillis(year: Int, monthZeroBased: Int, day: Int, hour: Int, minute: Int, second: Int): Long =
            Calendar.getInstance(utc).apply {
                set(Calendar.YEAR, year)
                set(Calendar.MONTH, monthZeroBased)
                set(Calendar.DAY_OF_MONTH, day)
                set(Calendar.HOUR_OF_DAY, hour)
                set(Calendar.MINUTE, minute)
                set(Calendar.SECOND, second)
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis

        val cache = MirrorScene.PosterDateCache(timeZoneProvider = { utc })

        // 2026-12-31 is Thursday ("Perşembe" in tr-TR)
        val morning = utcMillis(2026, Calendar.DECEMBER, 31, 8, 0, 0)
        val afternoon = utcMillis(2026, Calendar.DECEMBER, 31, 14, 30, 0)
        val lateNight = utcMillis(2026, Calendar.DECEMBER, 31, 23, 59, 59)

        cache.refreshIfNeeded(morning)
        assertEquals(1, cache.formatCount)
        assertEquals("Perşembe", cache.dayName)
        assertEquals("31", cache.dayNumber)

        cache.refreshIfNeeded(afternoon)
        cache.refreshIfNeeded(lateNight)
        assertEquals(1, cache.formatCount)
        assertEquals("Perşembe", cache.dayName)
        assertEquals("31", cache.dayNumber)

        // 2027-01-01 is Friday ("Cuma" in tr-TR) — crosses midnight and year boundary
        val nextDayMidnight = utcMillis(2027, Calendar.JANUARY, 1, 0, 0, 0)
        val nextDayNoon = utcMillis(2027, Calendar.JANUARY, 1, 12, 0, 0)

        cache.refreshIfNeeded(nextDayMidnight)
        assertEquals(2, cache.formatCount)
        assertEquals("Cuma", cache.dayName)
        assertEquals("1", cache.dayNumber)

        cache.refreshIfNeeded(nextDayNoon)
        assertEquals(2, cache.formatCount)
        assertEquals("Cuma", cache.dayName)
        assertEquals("1", cache.dayNumber)
    }
}
