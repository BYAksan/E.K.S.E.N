package com.vision.kiosk.ui

import com.vision.kiosk.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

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
        assertEquals(R.drawable.bg_night_line_strong, NightPalette.drawableResForAttr(R.attr.visionPillActiveDrawable))
        assertEquals(R.drawable.bg_night_line_strong, NightPalette.drawableResForAttr(R.attr.visionPrimaryButtonDrawable))
        assertEquals(R.drawable.bg_night_ring, NightPalette.drawableResForAttr(R.attr.visionHeroDrawable))
        assertEquals(R.drawable.bg_night_flat, NightPalette.drawableResForAttr(R.attr.visionBadgeNeutralDrawable))
        assertEquals(R.drawable.bg_night_flat, NightPalette.drawableResForAttr(R.attr.visionPillInactiveDrawable))
    }

    private fun locateColorsXml(): File? {
        val candidates = listOf(
            File("src/main/res/values/colors.xml"),
            File("app/src/main/res/values/colors.xml"),
            File("android-kiosk/app/src/main/res/values/colors.xml")
        )
        return candidates.firstOrNull { it.isFile }
    }
}
