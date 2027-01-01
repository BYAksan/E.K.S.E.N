package com.vision.kiosk.ui

import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class KioskFormAndInputTest {

    private fun mainDir(): File {
        val candidates = listOf(File("src/main"), File("app/src/main"))
        return candidates.firstOrNull { it.isDirectory }
            ?: error("Android src/main directory not found from ${File(".").absolutePath}")
    }

    @Test
    fun noExtractImeOptionsAlwaysIncludesFlagNoExtractUi() {
        val defaultOpts = KioskInputField.noExtractImeOptions()
        assertTrue((defaultOpts and EditorInfo.IME_FLAG_NO_EXTRACT_UI) != 0)

        val searchOpts = KioskInputField.noExtractImeOptions(EditorInfo.IME_ACTION_SEARCH)
        assertTrue((searchOpts and EditorInfo.IME_FLAG_NO_EXTRACT_UI) != 0)
        assertEquals(EditorInfo.IME_ACTION_SEARCH, searchOpts and EditorInfo.IME_MASK_ACTION)

        val doneOpts = KioskInputField.noExtractImeOptions(EditorInfo.IME_ACTION_DONE)
        assertTrue((doneOpts and EditorInfo.IME_FLAG_NO_EXTRACT_UI) != 0)
        assertEquals(EditorInfo.IME_ACTION_DONE, doneOpts and EditorInfo.IME_MASK_ACTION)
    }

    @Test
    fun isSearchEditorActionRecognizesSearchDoneAndEnterKeyDown() {
        assertTrue(KioskInputField.isSearchEditorAction(EditorInfo.IME_ACTION_SEARCH))
        assertTrue(KioskInputField.isSearchEditorAction(EditorInfo.IME_ACTION_DONE))
        assertTrue(
            KioskInputField.isSearchEditorAction(
                EditorInfo.IME_NULL,
                KeyEvent.KEYCODE_ENTER,
                KeyEvent.ACTION_DOWN
            )
        )
        assertFalse(
            KioskInputField.isSearchEditorAction(
                EditorInfo.IME_NULL,
                KeyEvent.KEYCODE_ENTER,
                KeyEvent.ACTION_UP
            )
        )
        assertFalse(KioskInputField.isSearchEditorAction(EditorInfo.IME_ACTION_NEXT))
    }

    @Test
    fun validateRequiredUrlRejectsBlankAndInvalidUrls() {
        assertEquals(
            "empty",
            KioskFormValidators.validateRequiredUrl("   ", "empty", "invalid")
        )
        assertEquals(
            "invalid",
            KioskFormValidators.validateRequiredUrl("ftp://192.168.1.10", "empty", "invalid")
        )
        assertEquals(
            "invalid",
            KioskFormValidators.validateRequiredUrl("192.168.1.10:8080", "empty", "invalid")
        )
        assertNull(
            KioskFormValidators.validateRequiredUrl("http://192.168.1.10:8080", "empty", "invalid")
        )
        assertNull(
            KioskFormValidators.validateRequiredUrl(" https://api.openai.com ", "empty", "invalid")
        )
    }

    @Test
    fun validateShortcutFormReportsPerFieldErrors() {
        val bothErrors = KioskFormValidators.validateShortcutForm(
            title = "  ",
            url = "not-a-url",
            titleFieldId = "title",
            urlFieldId = "url",
            titleEmptyError = "title-err",
            invalidUrlError = "url-err"
        )
        assertEquals(mapOf("title" to "title-err", "url" to "url-err"), bothErrors)

        val onlyUrlError = KioskFormValidators.validateShortcutForm(
            title = "Grafana",
            url = "",
            titleFieldId = "title",
            urlFieldId = "url",
            titleEmptyError = "title-err",
            invalidUrlError = "url-err"
        )
        assertEquals(mapOf("url" to "url-err"), onlyUrlError)

        val valid = KioskFormValidators.validateShortcutForm(
            title = "Grafana",
            url = "http://192.168.1.10:3000",
            titleFieldId = "title",
            urlFieldId = "url",
            titleEmptyError = "title-err",
            invalidUrlError = "url-err"
        )
        assertTrue(valid.isEmpty())
    }

    @Test
    fun parseCoordinateInRangeValidatesBoundsAndCommaDecimals() {
        assertEquals(39.9334, KioskFormValidators.parseCoordinateInRange("39,9334", 90.0)!!, 1e-6)
        assertEquals(-90.0, KioskFormValidators.parseCoordinateInRange("-90", 90.0)!!, 1e-6)
        assertEquals(180.0, KioskFormValidators.parseCoordinateInRange("180.0", 180.0)!!, 1e-6)
        assertNull(KioskFormValidators.parseCoordinateInRange("90.1", 90.0))
        assertNull(KioskFormValidators.parseCoordinateInRange("-181", 180.0))
        assertNull(KioskFormValidators.parseCoordinateInRange("abc", 90.0))
        assertNull(KioskFormValidators.parseCoordinateInRange("", 90.0))
    }

    @Test
    fun dialogMarketDetailConverterInputsHaveNoExtractUiAndActionDone() {
        val xml = File(mainDir(), "res/layout/dialog_market_detail.xml")
        val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(xml)
        val androidNs = "http://schemas.android.com/apk/res/android"
        val editTexts = doc.getElementsByTagName("EditText")
        val imeById = mutableMapOf<String, String>()
        for (i in 0 until editTexts.length) {
            val el = editTexts.item(i) as org.w3c.dom.Element
            val id = el.getAttributeNS(androidNs, "id").removePrefix("@+id/").removePrefix("@id/")
            imeById[id] = el.getAttributeNS(androidNs, "imeOptions")
        }
        for (expectedId in listOf("marketConverterUnitInput", "marketConverterTryInput")) {
            val ime = imeById[expectedId]
            assertNotNull("$expectedId should exist in dialog_market_detail.xml", ime)
            assertTrue("$expectedId should include flagNoExtractUi", ime!!.contains("flagNoExtractUi"))
            assertTrue("$expectedId should include actionDone", ime.contains("actionDone"))
        }
    }

    @Test
    fun controllersDoNotImportPlatformAlertDialog() {
        val javaDir = File(mainDir(), "java/com/vision/kiosk/ui/controllers")
        for (fileName in listOf("AppsTabController.kt", "AiTabController.kt")) {
            val text = File(javaDir, fileName).readText()
            assertFalse(
                "$fileName must not import platform android.app.AlertDialog",
                text.contains("import android.app.AlertDialog")
            )
        }
    }

    @Test
    fun settingsActivityAppliesImePaddingOnlyToContentScroll() {
        val text = File(mainDir(), "java/com/vision/kiosk/SettingsActivity.kt").readText()
        assertTrue(
            "SettingsActivity should call SystemUi.applyImePadding(binding.contentScroll)",
            text.contains("SystemUi.applyImePadding(binding.contentScroll)")
        )
    }
}
