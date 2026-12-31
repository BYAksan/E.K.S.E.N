package com.vision.kiosk.ui

import com.vision.kiosk.SettingsActivity
import com.vision.kiosk.ui.controllers.MonitorController
import com.vision.kiosk.util.ServiceHealth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AccessibilitySemanticsTest {

    // ---------- MetricGaugeView ----------

    @Test
    fun metricGauge_stateDescriptionReflectsPercentAndLevel() {
        assertEquals(
            "%45, Normal",
            MetricGaugeView.formatStateDescription(0.45f, 0.60f, 0.80f, "Normal", "Uyarı", "Kritik")
        )
        assertEquals(
            "%65, Uyarı",
            MetricGaugeView.formatStateDescription(0.65f, 0.60f, 0.80f, "Normal", "Uyarı", "Kritik")
        )
        assertEquals(
            "%92, Kritik",
            MetricGaugeView.formatStateDescription(0.92f, 0.60f, 0.80f, "Normal", "Uyarı", "Kritik")
        )
    }

    @Test
    fun metricGauge_disabledThresholdsStayNormalAndCoerceBounds() {
        assertEquals(
            "%100, Normal",
            MetricGaugeView.formatStateDescription(1.5f, -1f, -1f, "Normal", "Uyarı", "Kritik")
        )
        assertEquals(
            "%0, Normal",
            MetricGaugeView.formatStateDescription(Float.NaN, 0.60f, 0.80f, "Normal", "Uyarı", "Kritik")
        )
    }

    // ---------- SparklineView ----------

    @Test
    fun sparkline_emptyValuesUsesEmptyDescription() {
        val desc = SparklineView.formatAccessibilityDescription(
            values = emptyList(),
            decimalPrecision = null,
            emptyLabel = "Grafik verisi yok",
            summaryFormat = { last, min, max -> "Son değer $last, en düşük $min, en yüksek $max" }
        )
        assertEquals("Grafik verisi yok", desc)
    }

    @Test
    fun sparkline_formatsLastMinMaxWithDefaultAndFixedPrecision() {
        val defaultDesc = SparklineView.formatAccessibilityDescription(
            values = listOf(12f, 48.4f, 25f),
            decimalPrecision = null,
            emptyLabel = "Grafik verisi yok",
            summaryFormat = { last, min, max -> "Son değer $last, en düşük $min, en yüksek $max" }
        )
        assertEquals("Son değer 25, en düşük 12, en yüksek 48.4", defaultDesc)

        val fixedDesc = SparklineView.formatAccessibilityDescription(
            values = listOf(34.125f, 34.5f, 34.25f),
            decimalPrecision = 2,
            emptyLabel = "Grafik verisi yok",
            summaryFormat = { last, min, max -> "Son değer $last, en düşük $min, en yüksek $max" }
        )
        assertEquals("Son değer 34.25, en düşük 34.13, en yüksek 34.50", fixedDesc)
    }

    @Test
    fun sparkline_singleFlatValueReportsExactMinMax() {
        val desc = SparklineView.formatAccessibilityDescription(
            values = listOf(42f),
            decimalPrecision = null,
            emptyLabel = "Grafik verisi yok",
            summaryFormat = { last, min, max -> "Son değer $last, en düşük $min, en yüksek $max" }
        )
        assertEquals("Son değer 42, en düşük 42, en yüksek 42", desc)
    }

    // ---------- TodoCheckView ----------

    @Test
    fun todoCheck_stateDescriptionMatchesCheckedFlag() {
        assertEquals("Tamamlandı", TodoCheckView.stateDescriptionFor(true, "Tamamlandı", "Tamamlanmadı"))
        assertEquals("Tamamlanmadı", TodoCheckView.stateDescriptionFor(false, "Tamamlandı", "Tamamlanmadı"))
    }

    // ---------- FaceView ----------

    @Test
    fun faceView_formatsClockAndOnlyUpdatesWhenMinutesChange() {
        assertEquals("Saat 00:05", FaceView.formatClockDescription(5))
        assertEquals("Saat 09:30", FaceView.formatClockDescription(9 * 60 + 30))
        assertEquals("Saat 23:59", FaceView.formatClockDescription(23 * 60 + 59))

        assertTrue(FaceView.shouldUpdateClockDescription(FaceView.NO_ANNOUNCED_MINUTES, 540))
        assertFalse(FaceView.shouldUpdateClockDescription(540, 540))
        assertTrue(FaceView.shouldUpdateClockDescription(540, 541))
    }

    // ---------- ServiceHealthDrawable ----------

    @Test
    fun serviceHealth_usesDistinctGeometricShapePerState() {
        assertEquals(
            ServiceHealthDrawable.IndicatorShape.FILLED_CIRCLE,
            ServiceHealthDrawable.shapeFor(ServiceHealth.RUNNING)
        )
        assertEquals(
            ServiceHealthDrawable.IndicatorShape.TRIANGLE,
            ServiceHealthDrawable.shapeFor(ServiceHealth.WARNING)
        )
        assertEquals(
            ServiceHealthDrawable.IndicatorShape.HOLLOW_RING,
            ServiceHealthDrawable.shapeFor(ServiceHealth.DOWN)
        )
        assertEquals(3, ServiceHealth.entries.map { ServiceHealthDrawable.shapeFor(it) }.toSet().size)
        assertEquals("Jellyfin: Uyarı", ServiceHealthDrawable.contentDescription("Jellyfin", "Uyarı"))
    }

    // ---------- MonitorController ----------

    @Test
    fun monitorController_classifiesNormalWarningAndCriticalLevels() {
        assertEquals(
            MetricGaugeMath.GaugeLevel.NORMAL,
            MonitorController.metricLevel(null, warnAt = 60.0, dangerAt = 80.0)
        )
        assertEquals(
            MetricGaugeMath.GaugeLevel.NORMAL,
            MonitorController.metricLevel(59.9, warnAt = 60.0, dangerAt = 80.0)
        )
        assertEquals(
            MetricGaugeMath.GaugeLevel.WARNING,
            MonitorController.metricLevel(60.0, warnAt = 60.0, dangerAt = 80.0)
        )
        assertEquals(
            MetricGaugeMath.GaugeLevel.CRITICAL,
            MonitorController.metricLevel(80.0, warnAt = 60.0, dangerAt = 80.0)
        )
        assertEquals(
            MetricGaugeMath.GaugeLevel.CRITICAL,
            MonitorController.metricLevel(95.0, dangerAt = 95.0)
        )
    }

    // ---------- SettingsActivity market reordering ----------

    @Test
    fun settingsMarketReorder_movesUpAndDownAndGuardsBounds() {
        val initial = listOf("USDTRY=X", "EURTRY=X", "BTC-USD")

        assertNull(SettingsActivity.reorderMarketSymbols(initial, "USDTRY=X", -1))
        assertNull(SettingsActivity.reorderMarketSymbols(initial, "BTC-USD", +1))
        assertNull(SettingsActivity.reorderMarketSymbols(initial, "UNKNOWN", -1))
        assertNull(SettingsActivity.reorderMarketSymbols(initial, "EURTRY=X", 0))

        assertEquals(
            listOf("EURTRY=X", "USDTRY=X", "BTC-USD"),
            SettingsActivity.reorderMarketSymbols(initial, "EURTRY=X", -1)
        )
        assertEquals(
            listOf("USDTRY=X", "BTC-USD", "EURTRY=X"),
            SettingsActivity.reorderMarketSymbols(initial, "EURTRY=X", +1)
        )
    }
}
