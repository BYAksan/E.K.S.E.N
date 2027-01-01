package com.vision.kiosk.ui

import com.vision.kiosk.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class NightPaletteTest {

    @Test
    fun nightAmberConstants_meetWcagAaOnRootBlack() {
        val tokens = listOf(
            "night_amber_primary" to NightPalette.AMBER_PRIMARY_HEX,
            "night_amber_secondary" to NightPalette.AMBER_SECONDARY_HEX,
            "night_amber_muted" to NightPalette.AMBER_MUTED_HEX
        )
        for ((name, hex) in tokens) {
            val ratio = NightPalette.contrastRatio(hex, NightPalette.ROOT_BLACK_HEX)
            assertTrue(
                "$name ($hex) on ${NightPalette.ROOT_BLACK_HEX} contrast $ratio < ${NightPalette.WCAG_AA_NORMAL_TEXT}",
                ratio >= NightPalette.WCAG_AA_NORMAL_TEXT
            )
        }
    }

    @Test
    fun nightAmberConstants_meetWcagAaOnOptionalNightSurface() {
        val tokens = listOf(
            "night_amber_primary" to NightPalette.AMBER_PRIMARY_HEX,
            "night_amber_secondary" to NightPalette.AMBER_SECONDARY_HEX,
            "night_amber_muted" to NightPalette.AMBER_MUTED_HEX
        )
        for ((name, hex) in tokens) {
            val ratio = NightPalette.contrastRatio(hex, NightPalette.SURFACE_HEX)
            assertTrue(
                "$name ($hex) on ${NightPalette.SURFACE_HEX} contrast $ratio < ${NightPalette.WCAG_AA_NORMAL_TEXT}",
                ratio >= NightPalette.WCAG_AA_NORMAL_TEXT
            )
        }
    }

    @Test
    fun colorsXmlNightTokens_matchConstantsAndMeetWcagAa() {
        val colorsXml = locateColorsXml()
        assertNotNull("colors.xml bulunamadı", colorsXml)
        val xml = colorsXml!!.readText()

        fun extractColor(name: String): String {
            val match = Regex("""<color\s+name="$name"\s*>\s*(#[0-9A-Fa-f]{6})\s*</color>""").find(xml)
            assertNotNull("$name colors.xml içinde bulunamadı", match)
            return match!!.groupValues[1].uppercase()
        }

        val rootBlack = extractColor("night_root_black")
        val primary = extractColor("night_amber_primary")
        val secondary = extractColor("night_amber_secondary")
        val muted = extractColor("night_amber_muted")

        assertEquals(NightPalette.ROOT_BLACK_HEX, rootBlack)
        assertEquals(NightPalette.AMBER_PRIMARY_HEX, primary)
        assertEquals(NightPalette.AMBER_SECONDARY_HEX, secondary)
        assertEquals(NightPalette.AMBER_MUTED_HEX, muted)

        for (fg in listOf(primary, secondary, muted)) {
            assertTrue(
                "$fg on $rootBlack must be >= 4.5:1",
                NightPalette.contrastRatio(fg, rootBlack) >= NightPalette.WCAG_AA_NORMAL_TEXT
            )
            assertTrue(
                "$fg on ${NightPalette.SURFACE_HEX} must be >= 4.5:1",
                NightPalette.contrastRatio(fg, NightPalette.SURFACE_HEX) >= NightPalette.WCAG_AA_NORMAL_TEXT
            )
        }
    }

    @Test
    fun colorResForAttr_mapsVisionAttrsToNightAmberPalette() {
        assertEquals(R.color.night_root_black, NightPalette.colorResForAttr(R.attr.visionBackground))
        assertEquals(R.color.night_root_black, NightPalette.colorResForAttr(R.attr.visionTopBarBg))
        assertEquals(R.color.night_root_black, NightPalette.colorResForAttr(R.attr.visionDialogSurface))
        assertEquals(R.color.night_amber_primary, NightPalette.colorResForAttr(R.attr.visionTextPrimary))
        assertEquals(R.color.night_amber_primary, NightPalette.colorResForAttr(R.attr.visionAccent))
        assertEquals(R.color.night_amber_primary, NightPalette.colorResForAttr(R.attr.visionDanger))
        assertEquals(R.color.night_amber_primary, NightPalette.colorResForAttr(R.attr.visionWarning))
        assertEquals(R.color.night_amber_secondary, NightPalette.colorResForAttr(R.attr.visionTextBody))
        assertEquals(R.color.night_amber_secondary, NightPalette.colorResForAttr(R.attr.visionTextSecondary))
        assertEquals(R.color.night_amber_secondary, NightPalette.colorResForAttr(R.attr.visionSuccess))
        assertEquals(R.color.night_amber_muted, NightPalette.colorResForAttr(R.attr.visionTextMuted))
        assertEquals(R.color.night_amber_track, NightPalette.colorResForAttr(R.attr.visionDividerColor))
        assertEquals(R.color.night_amber_track, NightPalette.colorResForAttr(R.attr.visionBorderColor))
    }

    @Test
    fun drawableResForAttr_mapsVisionDrawablesToNightDrawables() {
        assertEquals(R.drawable.bg_night_line, NightPalette.drawableResForAttr(R.attr.visionCardDrawable))
        assertEquals(R.drawable.bg_night_line, NightPalette.drawableResForAttr(R.attr.visionCardAltDrawable))
        assertEquals(R.drawable.bg_night_line, NightPalette.drawableResForAttr(R.attr.visionButtonDrawable))
        assertEquals(R.drawable.bg_night_dialog, NightPalette.drawableResForAttr(R.attr.visionDialogDrawable))
        assertEquals(R.drawable.bg_night_line, NightPalette.drawableResForAttr(R.attr.visionDangerButtonDrawable))
        assertEquals(R.drawable.bg_night_line_strong, NightPalette.drawableResForAttr(R.attr.visionPillActiveDrawable))
        assertEquals(R.drawable.bg_night_line_strong, NightPalette.drawableResForAttr(R.attr.visionPrimaryButtonDrawable))
        assertEquals(R.drawable.bg_night_ring, NightPalette.drawableResForAttr(R.attr.visionHeroDrawable))
        assertEquals(R.drawable.bg_night_flat, NightPalette.drawableResForAttr(R.attr.visionBadgeNeutralDrawable))
        assertEquals(R.drawable.bg_night_flat, NightPalette.drawableResForAttr(R.attr.visionPillInactiveDrawable))
    }

    @Test
    fun marketDetailDialogLayout_usesOpaqueDialogDrawableAndVisibleCloseButton() {
        val layoutFile = locateResFile("layout/dialog_market_detail.xml")
        assertNotNull("dialog_market_detail.xml bulunamadı", layoutFile)
        val root = parseXml(layoutFile!!)

        val androidNs = "http://schemas.android.com/apk/res/android"
        assertEquals("@+id/marketDetailRoot", root.getAttributeNS(androidNs, "id"))
        assertEquals("?attr/visionDialogDrawable", root.getAttributeNS(androidNs, "background"))

        val closeBtn = findElementById(root, "btnMarketDetailClose")
        assertNotNull("btnMarketDetailClose bulunamadı", closeBtn)
        assertEquals("?attr/visionCardAltDrawable", closeBtn!!.getAttributeNS(androidNs, "background"))

        val dialogSurfaceDrawable = locateResFile("drawable/bg_dialog_surface.xml")
        assertNotNull("bg_dialog_surface.xml bulunamadı", dialogSurfaceDrawable)
        val dialogSurfaceXml = dialogSurfaceDrawable!!.readText()
        assertTrue(dialogSurfaceXml.contains("?attr/visionDialogSurface"))
        assertTrue(dialogSurfaceXml.contains("?attr/visionBorderColor"))
        assertTrue(dialogSurfaceXml.contains("?attr/visionCornerRadiusCardAlt"))

        val nightDialogDrawable = locateResFile("drawable/bg_night_dialog.xml")
        assertNotNull("bg_night_dialog.xml bulunamadı", nightDialogDrawable)
        val nightDialogXml = nightDialogDrawable!!.readText()
        assertTrue(nightDialogXml.contains("@color/night_root_black"))
        assertTrue(nightDialogXml.contains("@color/night_amber_track"))
    }

    @Test
    fun allSeventeenThemes_resolveOpaqueDialogSurfaceAndDialogDrawable() {
        val themesFile = locateResFile("values/themes.xml")
        assertNotNull("themes.xml bulunamadı", themesFile)
        val colorsFile = locateResFile("values/colors.xml")
        assertNotNull("colors.xml bulunamadı", colorsFile)

        val colorsMap = Regex("""<color\s+name="([^"]+)"\s*>\s*(#[0-9A-Fa-f]{6,8})\s*</color>""")
            .findAll(colorsFile!!.readText())
            .associate { it.groupValues[1] to it.groupValues[2].uppercase() }

        val themesRoot = parseXml(themesFile!!)
        val styleNodes = themesRoot.getElementsByTagName("style")
        val parents = mutableMapOf<String, String>()
        val itemsByStyle = mutableMapOf<String, Map<String, String>>()

        for (i in 0 until styleNodes.length) {
            val styleEl = styleNodes.item(i) as Element
            val name = styleEl.getAttribute("name")
            val parent = styleEl.getAttribute("parent")
            if (parent.isNotBlank()) parents[name] = parent
            val itemMap = mutableMapOf<String, String>()
            val children = styleEl.getElementsByTagName("item")
            for (j in 0 until children.length) {
                val itemEl = children.item(j) as Element
                itemMap[itemEl.getAttribute("name")] = itemEl.textContent.trim()
            }
            itemsByStyle[name] = itemMap
        }

        // Üç taban stilin tamamı visionDialogDrawable değerini @drawable/bg_dialog_surface olarak atamalı.
        for (baseStyle in listOf("Base.Theme.Vision", "Base.Theme.Vision.Flat", "Base.Theme.Vision.Flat.Light")) {
            assertEquals(
                "$baseStyle içinde visionDialogDrawable atanmalı",
                "@drawable/bg_dialog_surface",
                itemsByStyle[baseStyle]?.get("visionDialogDrawable")
            )
        }

        fun resolveAttr(styleName: String, attrName: String, depth: Int = 0): String? {
            require(depth < 16) { "Döngüsel tema referansı: $styleName -> $attrName" }
            var current: String? = styleName
            while (current != null) {
                val value = itemsByStyle[current]?.get(attrName)
                if (value != null) {
                    return if (value.startsWith("?attr/")) {
                        resolveAttr(styleName, value.removePrefix("?attr/"), depth + 1)
                    } else {
                        value
                    }
                }
                current = parents[current]
            }
            return null
        }

        val visionThemes = itemsByStyle.keys.filter { it.startsWith("Theme.Vision.") }.sorted()
        assertEquals("17 Vision teması bekleniyor", 17, visionThemes.size)

        for (theme in visionThemes) {
            assertEquals(
                "$theme visionDialogDrawable @drawable/bg_dialog_surface olmalı",
                "@drawable/bg_dialog_surface",
                resolveAttr(theme, "visionDialogDrawable")
            )
            val surfaceRef = resolveAttr(theme, "visionDialogSurface")
            assertNotNull("$theme visionDialogSurface çözülemedi", surfaceRef)
            assertNotEquals(
                "$theme visionDialogSurface şeffaf olamaz",
                "@android:color/transparent",
                surfaceRef
            )
            assertTrue(
                "$theme visionDialogSurface geçerli @color referansı olmalı: $surfaceRef",
                surfaceRef!!.startsWith("@color/")
            )
            val hex = colorsMap[surfaceRef.removePrefix("@color/")]
            assertNotNull("$theme için $surfaceRef colors.xml içinde bulunamadı", hex)
            val digits = hex!!.removePrefix("#")
            val isOpaque = digits.length == 6 || (digits.length == 8 && digits.startsWith("FF"))
            assertTrue("$theme diyalog yüzeyi opak olmalı ($surfaceRef = $hex)", isOpaque)
        }

        // ClassicMirror kendi @color/classic_surface_alt diyalog yüzeyini korumalı.
        assertEquals(
            "@color/classic_surface_alt",
            resolveAttr("Theme.Vision.ClassicMirror", "visionDialogSurface")
        )
    }

    private fun parseXml(file: File): Element {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
        }
        return factory.newDocumentBuilder().parse(file).documentElement
    }

    private fun findElementById(root: Element, targetId: String): Element? {
        val androidNs = "http://schemas.android.com/apk/res/android"
        val id = root.getAttributeNS(androidNs, "id")
            .removePrefix("@+id/")
            .removePrefix("@id/")
        if (id == targetId) return root
        val children = root.childNodes
        for (i in 0 until children.length) {
            val child = children.item(i)
            if (child is Element) {
                val found = findElementById(child, targetId)
                if (found != null) return found
            }
        }
        return null
    }

    @Test
    fun themesXml_definesNightActivityAndDialogOverlayStyles() {
        val themesXml = locateResFile("values/themes.xml")
        assertNotNull("themes.xml bulunamadı", themesXml)
        val xml = themesXml!!.readText()

        val nightThemeMatch = Regex(
            """<style\s+name="Theme\.Vision\.Night"\s+parent="Base\.Theme\.Vision"[^>]*>([\s\S]*?)</style>"""
        ).find(xml)
        assertNotNull("Theme.Vision.Night bulunamadı", nightThemeMatch)
        val nightThemeBody = nightThemeMatch!!.groupValues[1]
        for (expected in listOf(
            """name="visionBackground">@color/night_root_black""",
            """name="visionTopBarBg">@color/night_root_black""",
            """name="visionTextPrimary">@color/night_amber_primary""",
            """name="visionTextSecondary">@color/night_amber_secondary""",
            """name="visionTextMuted">@color/night_amber_muted""",
            """name="visionDividerColor">@color/night_amber_track""",
            """name="visionCardDrawable">@drawable/bg_night_line""",
            """name="visionPrimaryButtonDrawable">@drawable/bg_night_line_strong""",
            """name="visionDangerButtonDrawable">@drawable/bg_night_line""",
            """name="visionPillInactiveDrawable">@drawable/bg_night_flat""",
            """name="visionDialogTheme">@style/ThemeOverlay.Vision.Dialog.Night"""
        )) {
            assertTrue("Theme.Vision.Night eksik token: $expected", nightThemeBody.contains(expected))
        }

        val dialogOverlayMatch = Regex(
            """<style\s+name="ThemeOverlay\.Vision\.Dialog\.Night"\s+parent="ThemeOverlay\.AppCompat\.Dialog\.Alert"[^>]*>([\s\S]*?)</style>"""
        ).find(xml)
        assertNotNull("ThemeOverlay.Vision.Dialog.Night bulunamadı", dialogOverlayMatch)
        val dialogOverlayBody = dialogOverlayMatch!!.groupValues[1]
        for (expected in listOf(
            """name="android:windowBackground">@color/night_root_black""",
            """name="android:background">@color/night_root_black""",
            """name="android:textColorPrimary">@color/night_amber_primary""",
            """name="android:textColorSecondary">@color/night_amber_secondary""",
            """name="colorAccent">@color/night_amber_primary"""
        )) {
            assertTrue("ThemeOverlay.Vision.Dialog.Night eksik token: $expected", dialogOverlayBody.contains(expected))
        }
    }

    @Test
    fun tabControllers_useAppCompatAlertDialogInsteadOfFrameworkAlertDialog() {
        for (relPath in listOf(
            "java/com/vision/kiosk/ui/controllers/AppsTabController.kt",
            "java/com/vision/kiosk/ui/controllers/AiTabController.kt"
        )) {
            val file = locateMainFile(relPath)
            assertNotNull("$relPath bulunamadı", file)
            val src = file!!.readText()
            assertTrue(
                "$relPath android.app.AlertDialog içe aktarmamalı",
                !src.contains("import android.app.AlertDialog")
            )
            assertTrue(
                "$relPath androidx.appcompat.app.AlertDialog içe aktarmalı",
                src.contains("import androidx.appcompat.app.AlertDialog")
            )
        }
    }

    private fun locateColorsXml(): File? = locateResFile("values/colors.xml")

    private fun locateResFile(relPath: String): File? = locateMainFile("res/$relPath")

    private fun locateMainFile(relPath: String): File? {
        val candidates = listOf(
            File("src/main/$relPath"),
            File("app/src/main/$relPath"),
            File("android-kiosk/app/src/main/$relPath")
        )
        return candidates.firstOrNull { it.isFile }
    }

    private fun locateColorsXml(): File? = locateResFile("values/colors.xml")
}
