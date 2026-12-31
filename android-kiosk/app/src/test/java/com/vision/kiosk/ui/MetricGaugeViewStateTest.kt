package com.vision.kiosk.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MetricGaugeViewStateTest {

    @Test
    fun updateFraction_skipsUnchangedAndNormalizedEquivalentValues() {
        val state = MetricGaugeView.GaugeState()

        // Default fraction is 0f; equivalent normalized inputs must not trigger updates
        assertFalse(state.updateFraction(0f))
        assertFalse(state.updateFraction(Float.NaN))
        assertFalse(state.updateFraction(-0.25f))

        // Changing fraction triggers update and changes accessibility description
        assertTrue(state.updateFraction(0.65f))
        assertFalse(state.updateFraction(0.65f))
        assertEquals(
            "%65, Uyarı",
            MetricGaugeView.formatStateDescription(
                fraction = state.fraction,
                warnAt = 0.60f,
                dangerAt = 0.80f,
                normalLabel = "Normal",
                warningLabel = "Uyarı",
                criticalLabel = "Kritik"
            )
        )

        // Upper-bound coercion: 1.0f and >1.0f normalize to the same value
        assertTrue(state.updateFraction(1.4f))
        assertEquals(1f, state.fraction, 0f)
        assertFalse(state.updateFraction(1f))
        assertFalse(state.updateFraction(2f))
    }

    @Test
    fun updateThresholds_skipsUnchangedAndUpdatesAccessibilityLevelOnChange() {
        val state = MetricGaugeView.GaugeState(fraction = 0.70f)

        // Default thresholds are (-1f, -1f)
        assertFalse(state.updateThresholds(-1f, -1f))
        assertEquals(
            "%70, Normal",
            MetricGaugeView.formatStateDescription(state.fraction, state.warnAt, state.dangerAt, "Normal", "Uyarı", "Kritik")
        )

        assertTrue(state.updateThresholds(0.60f, 0.80f))
        assertFalse(state.updateThresholds(0.60f, 0.80f))
        assertEquals(
            "%70, Uyarı",
            MetricGaugeView.formatStateDescription(state.fraction, state.warnAt, state.dangerAt, "Normal", "Uyarı", "Kritik")
        )

        assertTrue(state.updateThresholds(0.60f, 0.70f))
        assertEquals(
            "%70, Kritik",
            MetricGaugeView.formatStateDescription(state.fraction, state.warnAt, state.dangerAt, "Normal", "Uyarı", "Kritik")
        )
    }

    @Test
    fun updateColors_skipsWhenAllColorsMatchAndTriggersWhenAnyColorDiffers() {
        val state = MetricGaugeView.GaugeState(
            trackColor = 0x111111,
            fillColor = 0x222222,
            warnColor = 0x333333,
            dangerColor = 0x444444,
            tickColor = 0x555555
        )

        assertFalse(state.updateColors(0x111111, 0x222222, 0x333333, 0x444444, 0x555555))
        assertTrue(state.updateColors(0x111111, 0x222222, 0x333333, 0x999999, 0x555555))
        assertFalse(state.updateColors(0x111111, 0x222222, 0x333333, 0x999999, 0x555555))
    }
}
