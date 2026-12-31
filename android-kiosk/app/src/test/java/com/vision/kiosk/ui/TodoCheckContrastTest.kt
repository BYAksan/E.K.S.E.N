package com.vision.kiosk.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

class TodoCheckContrastTest {

    @Test
    fun allVisionThemes_meetWcagNonTextContrastForTodoCheckmark() {
        val resValuesDir = resolveResValuesDir()
        val colors = parseColors(File(resValuesDir, "colors.xml"))
        val themes = parseVisionThemes(File(resValuesDir, "themes.xml"))

        assertTrue("Expected at least 17 Theme.Vision.* styles, found ${themes.size}", themes.size >= 17)

        for ((themeName, attrs) in themes) {
            val accentRef = attrs["visionAccent"]
            assertNotNull("$themeName is missing visionAccent", accentRef)

            val checkRef = attrs["visionPrimaryButtonTextColor"]
            assertNotNull("$themeName is missing visionPrimaryButtonTextColor", checkRef)

            val accentHex = resolveColorHex(accentRef!!, colors, themeName, "visionAccent")
            val checkHex = resolveColorHex(checkRef!!, colors, themeName, "visionPrimaryButtonTextColor")

            val ratio = contrastRatio(parseRgb(accentHex), parseRgb(checkHex))
            assertTrue(
                "$themeName: visionPrimaryButtonTextColor ($checkHex) on visionAccent ($accentHex) " +
                    "has contrast %.2f:1 (< 3.0:1)".format(ratio),
                ratio >= 3.0
            )
        }
    }

    @Test
    fun contrastRatio_matchesWcagReferenceValues() {
        assertEquals(21.0, contrastRatio(parseRgb("#FFFFFF"), parseRgb("#000000")), 0.01)
        assertEquals(1.0, contrastRatio(parseRgb("#FFFFFF"), parseRgb("#FFFFFF")), 0.01)
    }

    private fun resolveResValuesDir(): File {
        val candidates = listOf(
            File("src/main/res/values"),
            File("app/src/main/res/values")
        )
        return candidates.firstOrNull { File(it, "themes.xml").isFile && File(it, "colors.xml").isFile }
            ?: error("Could not locate res/values directory from working dir ${File(".").absolutePath}")
    }

    private fun parseColors(file: File): Map<String, String> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val nodes = doc.getElementsByTagName("color")
        val map = mutableMapOf<String, String>()
        for (i in 0 until nodes.length) {
            val el = nodes.item(i) as Element
            val name = el.getAttribute("name").trim()
            val value = el.textContent.trim()
            if (name.isNotEmpty()) {
                map[name] = value
            }
        }
        return map
    }

    private fun parseVisionThemes(file: File): Map<String, Map<String, String>> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val styles = doc.getElementsByTagName("style")
        val result = linkedMapOf<String, Map<String, String>>()
        for (i in 0 until styles.length) {
            val styleEl = styles.item(i) as Element
            val styleName = styleEl.getAttribute("name").trim()
            if (!styleName.startsWith("Theme.Vision.")) continue

            val items = mutableMapOf<String, String>()
            val itemNodes = styleEl.getElementsByTagName("item")
            for (j in 0 until itemNodes.length) {
                val itemEl = itemNodes.item(j) as Element
                val attrName = itemEl.getAttribute("name").trim()
                items[attrName] = itemEl.textContent.trim()
            }
            result[styleName] = items
        }
        return result
    }

    private fun resolveColorHex(
        raw: String,
        colors: Map<String, String>,
        themeName: String,
        attrName: String
    ): String {
        var current = raw
        var depth = 0
        while (current.startsWith("@color/")) {
            check(depth++ < 10) { "$themeName/$attrName has cyclic color reference: $raw" }
            val key = current.removePrefix("@color/")
            current = colors[key]
                ?: error("$themeName/$attrName references missing color '$key'")
        }
        return current
    }

    private fun parseRgb(hex: String): Triple<Int, Int, Int> {
        val clean = hex.removePrefix("#")
        val rgbHex = when (clean.length) {
            6 -> clean
            8 -> clean.substring(2) // #AARRGGBB -> RRGGBB
            else -> error("Unsupported color format: $hex")
        }
        val r = rgbHex.substring(0, 2).toInt(16)
        val g = rgbHex.substring(2, 4).toInt(16)
        val b = rgbHex.substring(4, 6).toInt(16)
        return Triple(r, g, b)
    }

    private fun relativeLuminance(rgb: Triple<Int, Int, Int>): Double {
        fun channel(value: Int): Double {
            val c = value / 255.0
            return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(rgb.first) + 0.7152 * channel(rgb.second) + 0.0722 * channel(rgb.third)
    }

    private fun contrastRatio(c1: Triple<Int, Int, Int>, c2: Triple<Int, Int, Int>): Double {
        val l1 = relativeLuminance(c1)
        val l2 = relativeLuminance(c2)
        return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
    }
}
