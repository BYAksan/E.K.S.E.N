package com.vision.kiosk

import com.vision.kiosk.ui.MetricGaugeMath
import com.vision.kiosk.ui.MetricGaugeMath.GaugeLevel
import org.junit.Assert.assertEquals
import org.junit.Test

class MetricGaugeMathTest {

    private val eps = 0.0001f

    // ---------- fraction: normal aralık ----------

    @Test
    fun fraction_midpoint() {
        assertEquals(0.5f, MetricGaugeMath.fraction(5.0, 0.0, 10.0), eps)
    }

    @Test
    fun fraction_boundaries() {
        assertEquals(0.0f, MetricGaugeMath.fraction(0.0, 0.0, 10.0), eps)
        assertEquals(1.0f, MetricGaugeMath.fraction(10.0, 0.0, 10.0), eps)
        assertEquals(0.0f, MetricGaugeMath.fraction(0.0, 0.0, 100.0), eps)
        assertEquals(1.0f, MetricGaugeMath.fraction(100.0, 0.0, 100.0), eps)
    }

    @Test
    fun fraction_temperatureScale() {
        // 0..100°C ölçek: 60°C -> 0.60, 80°C -> 0.80
        assertEquals(0.60f, MetricGaugeMath.fraction(60.0, 0.0, 100.0), eps)
        assertEquals(0.80f, MetricGaugeMath.fraction(80.0, 0.0, 100.0), eps)
    }

    @Test
    fun fraction_coercesOutOfRange() {
        assertEquals(0.0f, MetricGaugeMath.fraction(-5.0, 0.0, 10.0), eps)
        assertEquals(1.0f, MetricGaugeMath.fraction(50.0, 0.0, 10.0), eps)
        assertEquals(0.0f, MetricGaugeMath.fraction(-1.0, 0.0, 100.0), eps)
        assertEquals(1.0f, MetricGaugeMath.fraction(101.0, 0.0, 100.0), eps)
    }

    @Test
    fun fraction_negativeRange() {
        // -40..60 aralığı: 10°C -> 0.5
        assertEquals(0.5f, MetricGaugeMath.fraction(10.0, -40.0, 60.0), eps)
        assertEquals(0.0f, MetricGaugeMath.fraction(-40.0, -40.0, 60.0), eps)
        assertEquals(1.0f, MetricGaugeMath.fraction(60.0, -40.0, 60.0), eps)
    }

    @Test
    fun fraction_degenerateRange() {
        // min == max: value >= max ise 1, değilse 0
        assertEquals(1.0f, MetricGaugeMath.fraction(5.0, 5.0, 5.0), eps)
        assertEquals(0.0f, MetricGaugeMath.fraction(4.9, 5.0, 5.0), eps)
        // min > max (bozuk): aynı kural
        assertEquals(1.0f, MetricGaugeMath.fraction(10.0, 20.0, 10.0), eps)
        assertEquals(0.0f, MetricGaugeMath.fraction(9.0, 20.0, 10.0), eps)
        // 0/0 RAM durumu: value(0) >= max(0) olduğu için 1 döner (kenar durumu açıkça sabitlenir)
        assertEquals(1.0f, MetricGaugeMath.fraction(0.0, 0.0, 0.0), eps)
    }

    @Test
    fun fraction_nanAndInfinities() {
        assertEquals(0.0f, MetricGaugeMath.fraction(Double.NaN, 0.0, 100.0), eps)
        assertEquals(1.0f, MetricGaugeMath.fraction(Double.POSITIVE_INFINITY, 0.0, 100.0), eps)
        assertEquals(0.0f, MetricGaugeMath.fraction(Double.NEGATIVE_INFINITY, 0.0, 100.0), eps)
    }

    @Test
    fun fraction_ramPercent() {
        // 2048 / 8192 MB -> 0.25
        assertEquals(0.25f, MetricGaugeMath.fraction(2048.0, 0.0, 8192.0), eps)
    }

    // ---------- level ----------

    @Test
    fun level_belowWarn_normal() {
        assertEquals(GaugeLevel.NORMAL, MetricGaugeMath.level(0.5f, 0.75f, 0.90f))
        assertEquals(GaugeLevel.NORMAL, MetricGaugeMath.level(0.0f, 0.75f, 0.90f))
        assertEquals(GaugeLevel.NORMAL, MetricGaugeMath.level(0.7499f, 0.75f, 0.90f))
    }

    @Test
    fun level_atWarn_warning() {
        assertEquals(GaugeLevel.WARNING, MetricGaugeMath.level(0.75f, 0.75f, 0.90f))
        assertEquals(GaugeLevel.WARNING, MetricGaugeMath.level(0.8999f, 0.75f, 0.90f))
    }

    @Test
    fun level_atDanger_critical() {
        assertEquals(GaugeLevel.CRITICAL, MetricGaugeMath.level(0.90f, 0.75f, 0.90f))
        assertEquals(GaugeLevel.CRITICAL, MetricGaugeMath.level(1.0f, 0.75f, 0.90f))
    }

    @Test
    fun level_tempThresholds() {
        // Sıcaklık: warn 0.60 (60°C), danger 0.80 (80°C)
        assertEquals(GaugeLevel.NORMAL, MetricGaugeMath.level(0.59f, 0.60f, 0.80f))
        assertEquals(GaugeLevel.WARNING, MetricGaugeMath.level(0.60f, 0.60f, 0.80f))
        assertEquals(GaugeLevel.WARNING, MetricGaugeMath.level(0.79f, 0.60f, 0.80f))
        assertEquals(GaugeLevel.CRITICAL, MetricGaugeMath.level(0.80f, 0.60f, 0.80f))
    }

    @Test
    fun level_fractionCoerced() {
        // fraction 0..1 dışıysa kırpılır: 1.5 -> 1.0 -> CRITICAL
        assertEquals(GaugeLevel.CRITICAL, MetricGaugeMath.level(1.5f, 0.75f, 0.90f))
        assertEquals(GaugeLevel.NORMAL, MetricGaugeMath.level(-0.5f, 0.75f, 0.90f))
    }

    @Test
    fun level_disabledThresholdsNeverTrigger() {
        // 2f gibi 0..1 dışı eşikler asla tetiklenmez
        assertEquals(GaugeLevel.NORMAL, MetricGaugeMath.level(1.0f, 2f, 2f))
        assertEquals(GaugeLevel.NORMAL, MetricGaugeMath.level(0.99f, 2f, 2f))
    }

    @Test
    fun level_dangerCheckedBeforeWarn() {
        // warnAt > dangerAt bozuk kullanımda danger önce gelir
        assertEquals(GaugeLevel.CRITICAL, MetricGaugeMath.level(0.85f, 0.90f, 0.80f))
        assertEquals(GaugeLevel.WARNING, MetricGaugeMath.level(0.95f, 0.90f, 2f))
    }

    @Test
    fun level_zeroThresholds() {
        // warn=0, danger=0: her şey (0 dahil) CRITICAL
        assertEquals(GaugeLevel.CRITICAL, MetricGaugeMath.level(0.0f, 0f, 0f))
        // warn=1, danger=1: yalnızca tam 1 eşiği aşar; altı NORMAL kalır
        assertEquals(GaugeLevel.NORMAL, MetricGaugeMath.level(0.999f, 1f, 1f))
        assertEquals(GaugeLevel.CRITICAL, MetricGaugeMath.level(1.0f, 1f, 1f))
        // warn=0.5, danger=1: 0.999 WARNING, 1.0 CRITICAL
        assertEquals(GaugeLevel.WARNING, MetricGaugeMath.level(0.999f, 0.5f, 1f))
        assertEquals(GaugeLevel.CRITICAL, MetricGaugeMath.level(1.0f, 0.5f, 1f))
    }
}
