package com.vision.kiosk

import com.vision.kiosk.ui.WordClock
import org.junit.Assert.assertEquals
import org.junit.Test

class WordClockTest {
    private fun say(hour: Int, minute: Int) = WordClock.words(hour, minute).joinToString(" ") { it.text }

    @Test
    fun readsTurkishTime() {
        assertEquals("SAAT BEŞ", say(5, 0))
        assertEquals("SAAT BEŞİ SEKİZ GEÇE", say(5, 8))
        assertEquals("SAAT DÖRDÜ ÇEYREK GEÇE", say(16, 15))
        assertEquals("SAAT ON İKİ BUÇUK", say(0, 30))
        assertEquals("SAAT ALTIYA YİRMİ BEŞ VAR", say(5, 35))
        assertEquals("SAAT ON BİRE ÇEYREK VAR", say(22, 45))
        assertEquals("SAAT ONU ON GEÇE", say(10, 10))
        assertEquals("SAAT BİRE BİR VAR", say(0, 59))
    }

    @Test
    fun everyMinuteFitsTheGrid() {
        for (hour in 0 until 24) for (minute in 0 until 60) {
            val words = WordClock.words(hour, minute)
            val grid = WordClock.grid(words)
            assertEquals(6, grid.size)
            for (row in grid) assertEquals(11, row.length)
            for (w in words) assertEquals(w.text, grid[w.row].substring(w.column, w.column + w.text.length))
        }
    }
}
