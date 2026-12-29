package com.vision.kiosk.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ResponsiveMetricsTest {

    // 1280×800 @ 160dpi -> 1280×800dp (SM-T530)
    // 1340×800 @ 213dpi -> 1007×601dp (Tab A9 @ 213dpi)
    // 1340×800 @ 240dpi -> 893×533dp  (Tab A9 @ 240dpi)

    @Test
    fun centeredCardWidthDp_clampsTo86Percent() {
        assertEquals(640, ResponsiveMetrics.centeredCardWidthDp(1280, 640))
        assertEquals(640, ResponsiveMetrics.centeredCardWidthDp(1007, 640))
        assertEquals(767, ResponsiveMetrics.centeredCardWidthDp(893, 900))
        assertEquals((893 * 0.86f).toInt(), ResponsiveMetrics.centeredCardWidthDp(893, 1200))
        assertEquals(0, ResponsiveMetrics.centeredCardWidthDp(0, 500))
        assertEquals(0, ResponsiveMetrics.centeredCardWidthDp(893, -10))
    }
}
