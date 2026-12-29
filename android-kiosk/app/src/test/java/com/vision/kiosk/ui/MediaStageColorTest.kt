package com.vision.kiosk.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MediaStageColorTest {
    private val pink = 0xFFF4B8D8.toInt()

    @Test
    fun edgeColor_picksMostCommonEdgeColor() {
        val pixels = IntArray(10) { if (it < 7) pink else 0xFF000000.toInt() }
        assertEquals(pink, MediaDisplayHelper.edgeColor(pixels))
    }

    @Test
    fun edgeColor_ignoresTransparentPixels() {
        assertNull(MediaDisplayHelper.edgeColor(IntArray(4) { 0x00FFFFFF }))
    }

    @Test
    fun ink_isBlackOnLightAndWhiteOnDark() {
        assertEquals(0xFF000000.toInt(), MediaDisplayHelper.inkFor(pink))
        assertEquals(0xFFFFFFFF.toInt(), MediaDisplayHelper.inkFor(0xFF101820.toInt()))
    }
}
