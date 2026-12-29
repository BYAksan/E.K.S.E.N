package com.vision.kiosk.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsPresetsTest {

    @Test
    fun symbolSearch_keepsTradableTypes_andLabelsBist() {
        val hits = SymbolSearch.parse(
            """{"quotes":[
              {"symbol":"THYAO.IS","shortname":"TURK HAVA YOLLARI","quoteType":"EQUITY","exchDisp":"IST"},
              {"symbol":"SAAPL=F","shortname":"Future","quoteType":"FUTURE"}]}"""
        )
        assertEquals(listOf(SymbolHit("THYAO.IS", "TURK HAVA YOLLARI", "Borsa İstanbul")), hits)
        assertTrue(SymbolSearch.parse("bozuk").isEmpty())
    }

    @Test
    fun symbolSearch_dropsForeignStocksAndCurrencies() {
        val hits = SymbolSearch.parse(
            """{"quotes":[
              {"symbol":"AAPL","quoteType":"EQUITY"},
              {"symbol":"USDTRY=X","quoteType":"CURRENCY"},
              {"symbol":"SOL-USD","shortname":"Solana USD","quoteType":"CRYPTOCURRENCY"}]}"""
        )
        assertEquals(listOf(SymbolHit("SOL-USD", "Solana", "Kripto")), hits)
    }

    @Test
    fun bistList_findsByCodeAndName_ignoringTurkishCase() {
        val all = BistList.parse(
            "IEYHO\tIsiklar Enerji ve Yapi Holding\nPASEU\tPasifik Eurasia Lojistik\nPAHOL\tPasifik Holding"
        )
        assertEquals("IEYHO.IS", BistList.rank(all, "İEYHO").first().symbol)
        assertEquals("IEYHO.IS", BistList.rank(all, "ışıklar").first().symbol)
        assertEquals("PASEU.IS", BistList.rank(all, "pase").single().symbol)
        assertEquals(2, BistList.rank(all, "pasifik").size)
        assertTrue(BistList.rank(all, "zzz").isEmpty())
    }

    @Test
    fun lanScanner_recognisesServers() {
        assertEquals(listOf("a", "b"), LanScanner.modelIds("""{"data":[{"id":"a"},{"id":"b"}]}"""))
        assertTrue(LanScanner.modelIds("OK").isEmpty())
        assertEquals("Ollama", LanScanner.aiName(11434, ""))
        assertEquals("llama-swap", LanScanner.aiName(8080, """{"owned_by":"llama-swap"}"""))
        assertTrue(LanScanner.isHomelabState("""{"services":[]}"""))
        assertFalse(LanScanner.isHomelabState("<html>"))
    }
}
