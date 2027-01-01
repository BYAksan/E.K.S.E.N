package com.vision.kiosk.ui

import android.content.Context
import android.graphics.drawable.Drawable
import androidx.annotation.ColorInt
import androidx.annotation.ColorRes
import androidx.annotation.DrawableRes
import androidx.core.content.ContextCompat
import com.vision.kiosk.R
import kotlin.math.pow

/**
 * Gece ve eko modlarında seçili gündüz temasından bağımsız olarak kullanılan
 * WCAG 2.1 AA uyumlu kehribar renk/çizim eşleyici.
 */
object NightPalette {

    const val ROOT_BLACK_HEX = "#000000"
    const val SURFACE_HEX = "#0D0906"
    const val AMBER_PRIMARY_HEX = "#F59E0B"
    const val AMBER_SECONDARY_HEX = "#D97706"
    const val AMBER_MUTED_HEX = "#C26A0A"
    const val AMBER_TRACK_HEX = "#451A03"

    const val WCAG_AA_NORMAL_TEXT = 4.5

    @ColorRes
    fun colorResForAttr(attr: Int): Int = when (attr) {
        R.attr.visionBackground,
        R.attr.visionSurface,
        R.attr.visionSurfaceAlt,
        R.attr.visionTopBarBg,
        R.attr.visionDialogSurface -> R.color.night_root_black

        R.attr.visionTextPrimary,
        R.attr.visionAccent,
        R.attr.visionDanger,
        R.attr.visionWarning,
        R.attr.visionPillActiveTextColor,
        R.attr.visionPrimaryButtonTextColor,
        R.attr.visionHeroTint -> R.color.night_amber_primary

        R.attr.visionTextMuted -> R.color.night_amber_muted

        R.attr.visionDividerColor,
        R.attr.visionBorderColor -> R.color.night_amber_track

        else -> R.color.night_amber_secondary
    }

    @DrawableRes
    fun drawableResForAttr(attr: Int): Int = when (attr) {
        R.attr.visionPillActiveDrawable,
        R.attr.visionPrimaryButtonDrawable -> R.drawable.bg_night_line_strong

        R.attr.visionCardDrawable,
        R.attr.visionCardAltDrawable,
        R.attr.visionButtonDrawable,
        R.attr.visionDangerButtonDrawable -> R.drawable.bg_night_line

        R.attr.visionDialogDrawable -> R.drawable.bg_night_dialog

        R.attr.visionHeroDrawable -> R.drawable.bg_night_ring

        R.attr.visionPillInactiveDrawable -> R.drawable.bg_night_flat

        else -> R.drawable.bg_night_flat
    }

    @ColorInt
    fun color(context: Context, attr: Int): Int =
        ContextCompat.getColor(context, colorResForAttr(attr))

    fun drawable(context: Context, attr: Int): Drawable? =
        ContextCompat.getDrawable(context, drawableResForAttr(attr))

    /** `#RRGGBB` renk kodunu 24-bit RGB tam sayıya dönüştürür. */
    fun parseHexRgb(hex: String): Int {
        val clean = hex.trim().removePrefix("#")
        require(clean.length == 6) { "Expected 6-digit hex color, got: $hex" }
        return clean.toInt(16)
    }

    /** WCAG 2.1 göreli parlaklık (0.0 – 1.0). */
    fun relativeLuminance(rgb: Int): Double {
        val r = linearize(((rgb shr 16) and 0xFF) / 255.0)
        val g = linearize(((rgb shr 8) and 0xFF) / 255.0)
        val b = linearize((rgb and 0xFF) / 255.0)
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    /** İki `#RRGGBB` rengi arasındaki WCAG 2.1 kontrast oranını (1.0 – 21.0) döner. */
    fun contrastRatio(fgHex: String, bgHex: String): Double {
        val l1 = relativeLuminance(parseHexRgb(fgHex))
        val l2 = relativeLuminance(parseHexRgb(bgHex))
        val lighter = maxOf(l1, l2)
        val darker = minOf(l1, l2)
        return (lighter + 0.05) / (darker + 0.05)
    }

    private fun linearize(channel: Double): Double =
        if (channel <= 0.04045) channel / 12.92 else ((channel + 0.055) / 1.055).pow(2.4)
}
