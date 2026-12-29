package com.vision.kiosk.ui

/**
 * Pure-Kotlin responsive layout metrics for tablets ranging from
 * SM-T530 (1280×800dp) to Galaxy Tab A9 (1007×601dp @ 213dpi, 893×533dp @ 240dpi).
 */
object ResponsiveMetrics {

    /** MagicMirror saat boyu (dp): 1006×601 ekranda 200. */
    fun mirrorClockDp(screenWidthDp: Int, screenHeightDp: Int): Float =
        minOf(screenWidthDp * 0.20f, screenHeightDp * 0.333f).coerceIn(140f, 240f)

    /** Clamps centered pairing/offline card width to at most 86% of screen width. */
    fun centeredCardWidthDp(screenWidthDp: Int, maxDp: Int): Int {
        val maxAllowed = (screenWidthDp.coerceAtLeast(0) * 0.86f).toInt()
        return minOf(maxDp.coerceAtLeast(0), maxAllowed)
    }
}
