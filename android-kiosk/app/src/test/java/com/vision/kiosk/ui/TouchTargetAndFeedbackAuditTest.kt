package com.vision.kiosk.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Statik XML denetimi:
 * 1) Tüm etkileşimli XML görünümlerinin >= 48dp dokunma hedefi eşiğini karşıladığını,
 * 2) Paylaşımlı ön plan dalga (foreground ripple) stillerinin doğru tanımlandığını ve uygulandığını,
 * 3) `btnRotate180` ve `btnSettings` düğmelerinin 88dp yan rayda örtüşmeden yan yana sığdığını,
 * 4) Referans `RulerSeekBar` etkileşiminin korunduğunu doğrular.
 */
class TouchTargetAndFeedbackAuditTest {

    companion object {
        private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
        private const val MIN_TOUCH_DP = 48f

        private val INTERACTIVE_TAGS = setOf(
            "Button",
            "ImageButton",
            "Switch",
            "SwitchCompat",
            "CheckBox",
            "RadioButton",
            "ToggleButton",
            "EditText",
            "Spinner",
            "SeekBar",
            "RulerSeekBar"
        )

        private val INTERACTIVE_STYLES = setOf(
            "@style/VisionInteractive",
            "@style/VisionInteractiveRounded",
            "@style/VisionInteractiveRailTab",
            "@style/VisionInteractiveBorderless"
        )

        private val NON_FEEDBACK_OVERLAY_IDS = setOf(
            "appsWebViewOverlay",
            "appsWebFullscreenContainer",
            // Yan menü ve perdesi yalnız alttaki içeriğe dokunuşu engeller.
            "topBar",
            "railScrim"
        )
    }

    private fun resDir(): File {
        val candidates = listOf(
            File("src/main/res"),
            File("app/src/main/res")
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("Android res directory not found from ${File(".").absolutePath}")
    }

    private fun parseXml(file: File): Element {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
        }
        return factory.newDocumentBuilder().parse(file).documentElement
    }

    private fun allElements(root: Element): List<Element> {
        val out = mutableListOf<Element>()
        fun visit(el: Element) {
            out.add(el)
            val children = el.childNodes
            for (i in 0 until children.length) {
                val n = children.item(i)
                if (n is Element) visit(n)
            }
        }
        visit(root)
        return out
    }

    private fun parseDp(raw: String?): Float? {
        if (raw.isNullOrBlank()) return null
        val match = Regex("^(\\d+(?:\\.\\d+)?)dp$").matchEntire(raw.trim()) ?: return null
        return match.groupValues[1].toFloatOrNull()
    }

    private fun viewId(el: Element): String =
        el.getAttributeNS(ANDROID_NS, "id").removePrefix("@+id/").removePrefix("@id/")

    private fun isInteractive(el: Element): Boolean {
        val tag = el.tagName.substringAfterLast('.')
        val clickable = el.getAttributeNS(ANDROID_NS, "clickable") == "true"
        val style = el.getAttribute("style")
        return clickable || tag in INTERACTIVE_TAGS || style in INTERACTIVE_STYLES
    }

    @Test
    fun allInteractiveXmlViewsMeet48dpTouchTargetThreshold() {
        val layoutDir = File(resDir(), "layout")
        val layoutFiles = layoutDir.listFiles { f -> f.extension == "xml" }?.sortedBy { it.name }.orEmpty()
        assertTrue("Layout XML files should exist", layoutFiles.isNotEmpty())

        val violations = mutableListOf<String>()
        var interactiveCount = 0

        for (file in layoutFiles) {
            for (el in allElements(parseXml(file))) {
                if (!isInteractive(el)) continue
                interactiveCount++
                val id = viewId(el).ifBlank { el.tagName }
                val rawW = el.getAttributeNS(ANDROID_NS, "layout_width")
                val rawH = el.getAttributeNS(ANDROID_NS, "layout_height")
                val hasWeight = el.getAttributeNS(ANDROID_NS, "layout_weight").isNotBlank()
                val wDp = if (rawW == "0dp" && hasWeight) null else parseDp(rawW)
                val hDp = if (rawH == "0dp" && hasWeight) null else parseDp(rawH)
                val minWDp = parseDp(el.getAttributeNS(ANDROID_NS, "minWidth"))
                val minHDp = parseDp(el.getAttributeNS(ANDROID_NS, "minHeight"))

                val effectiveW = listOfNotNull(wDp, minWDp).maxOrNull()
                val effectiveH = listOfNotNull(hDp, minHDp).maxOrNull()

                if (effectiveW != null && effectiveW < MIN_TOUCH_DP) {
                    violations.add("${file.name}#$id width=${effectiveW}dp < 48dp")
                }
                if (effectiveH != null && effectiveH < MIN_TOUCH_DP) {
                    violations.add("${file.name}#$id height=${effectiveH}dp < 48dp")
                }
            }
        }

        assertTrue("Expected at least 70 interactive XML views, found $interactiveCount", interactiveCount >= 70)
        assertTrue("Touch target violations:\n${violations.joinToString("\n")}", violations.isEmpty())
    }

    @Test
    fun interactiveButtonsChipsBadgesAndTabsHaveForegroundRippleFeedback() {
        val layoutDir = File(resDir(), "layout")
        val layoutFiles = layoutDir.listFiles { f -> f.extension == "xml" }?.sortedBy { it.name }.orEmpty()

        val missingFeedback = mutableListOf<String>()

        for (file in layoutFiles) {
            for (el in allElements(parseXml(file))) {
                if (!isInteractive(el)) continue
                val tag = el.tagName.substringAfterLast('.')
                val id = viewId(el)
                // EditText ve referans RulerSeekBar ile tam ekran dokunma kalkanları ripple gerektirmez
                if (tag == "EditText" || tag == "RulerSeekBar" || id in NON_FEEDBACK_OVERLAY_IDS) continue

                val style = el.getAttribute("style")
                val fg = el.getAttributeNS(ANDROID_NS, "foreground")
                val bg = el.getAttributeNS(ANDROID_NS, "background")

                val hasFeedback = style in INTERACTIVE_STYLES ||
                    fg.contains("selectableItemBackground") ||
                    fg.contains("fg_ripple_") ||
                    bg.contains("selectableItemBackground")

                if (!hasFeedback) {
                    missingFeedback.add("${file.name}#$id ($tag)")
                }
            }
        }

        assertTrue(
            "Interactive views missing ripple feedback:\n${missingFeedback.joinToString("\n")}",
            missingFeedback.isEmpty()
        )
    }

    @Test
    fun sideRailRotateAndSettingsShareOneRowWith48dpHeight() {
        val mainLayout = File(resDir(), "layout/activity_main.xml")
        val elements = allElements(parseXml(mainLayout))
        val byId = elements.associateBy { viewId(it) }

        val rotate = byId["btnRotate180"] ?: error("btnRotate180 not found")
        val settings = byId["btnSettings"] ?: error("btnSettings not found")
        val parent = rotate.parentNode as Element

        assertEquals("horizontal", parent.getAttributeNS(ANDROID_NS, "orientation"))
        assertEquals("0dp", rotate.getAttributeNS(ANDROID_NS, "layout_width"))
        assertEquals("48dp", rotate.getAttributeNS(ANDROID_NS, "layout_height"))
        assertEquals("0dp", settings.getAttributeNS(ANDROID_NS, "layout_width"))
        assertEquals("48dp", settings.getAttributeNS(ANDROID_NS, "layout_height"))
    }

    @Test
    fun sharedInteractiveStylesDefineForegroundAndOutlineClipping() {
        val stylesFile = File(resDir(), "values/styles.xml")
        val styles = allElements(parseXml(stylesFile))
            .filter { it.tagName == "style" }
            .associateBy { it.getAttribute("name") }

        val base = styles["VisionInteractive"] ?: error("VisionInteractive style missing")
        val rounded = styles["VisionInteractiveRounded"] ?: error("VisionInteractiveRounded style missing")
        val railTab = styles["VisionInteractiveRailTab"] ?: error("VisionInteractiveRailTab style missing")
        val borderless = styles["VisionInteractiveBorderless"] ?: error("VisionInteractiveBorderless style missing")

        fun itemsOf(styleEl: Element): Map<String, String> =
            allElements(styleEl)
                .filter { it.tagName == "item" }
                .associate { it.getAttribute("name") to it.textContent.trim() }

        assertEquals("?android:attr/selectableItemBackground", itemsOf(base)["android:foreground"])
        assertEquals("background", itemsOf(rounded)["android:outlineProvider"])
        assertEquals("true", itemsOf(rounded)["android:clipToOutline"])
        assertEquals("@drawable/fg_ripple_rail_tab", itemsOf(railTab)["android:foreground"])
        assertEquals("?android:attr/selectableItemBackgroundBorderless", itemsOf(borderless)["android:foreground"])
    }

    @Test
    fun rulerSeekBarReferencePatternIsPreserved() {
        val pcMedia = File(resDir(), "layout/layout_pc_media.xml")
        val seekBar = allElements(parseXml(pcMedia)).firstOrNull { viewId(it) == "mediaSeekBar" }
            ?: error("mediaSeekBar not found")
        assertEquals("com.vision.kiosk.ui.RulerSeekBar", seekBar.tagName)
        assertEquals("48dp", seekBar.getAttributeNS(ANDROID_NS, "minHeight"))
        assertFalse(seekBar.hasAttribute("style"))
    }
}
