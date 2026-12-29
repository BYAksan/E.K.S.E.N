package com.vision.kiosk

import com.vision.kiosk.ui.SparklineScaler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SparklineScalerTest {

    @Test
    fun clampToMax_keepsLast30() {
        val values = (1..35).map { it.toFloat() }
        val clamped = SparklineScaler.clampToMax(values)
        assertEquals(30, clamped.size)
        assertEquals(6f, clamped.first())
        assertEquals(35f, clamped.last())
    }

    @Test
    fun clampToMax_shortListUnchanged() {
        val values = listOf(3f, 1f, 2f)
        assertEquals(values, SparklineScaler.clampToMax(values))
    }

    @Test
    fun range_emptyIs0To100() {
        val r = SparklineScaler.range(emptyList())
        assertEquals(0f, r.start)
        assertEquals(100f, r.endInclusive)
    }

    @Test
    fun range_normalMinMax() {
        val r = SparklineScaler.range(listOf(10f, 42f, 18f))
        assertEquals(10f, r.start)
        assertEquals(42f, r.endInclusive)
    }

    @Test
    fun range_flatValuesExpandedToAvoidDivisionByZero() {
        val r = SparklineScaler.range(listOf(5f, 5f, 5f))
        assertTrue(r.endInclusive > r.start)
        // düz çizgi: tüm değerler orta hizada olmalı
        assertEquals(50f, SparklineScaler.yAt(5f, r.start, r.endInclusive, 100f, 0f), 0.001f)
    }

    @Test
    fun xAt_singlePointIsCentered() {
        assertEquals(50f, SparklineScaler.xAt(0, 1, 100f, 4f), 0.001f)
    }

    @Test
    fun xAt_spansPaddedWidth() {
        assertEquals(4f, SparklineScaler.xAt(0, 3, 100f, 4f), 0.001f)
        assertEquals(96f, SparklineScaler.xAt(2, 3, 100f, 4f), 0.001f)
        assertEquals(50f, SparklineScaler.xAt(1, 3, 100f, 4f), 0.001f)
    }

    @Test
    fun yAt_mapsInvertedAxis() {
        // min alta, max üste; y ekseni ters
        assertEquals(100f, SparklineScaler.yAt(0f, 0f, 100f, 100f, 0f), 0.001f)
        assertEquals(0f, SparklineScaler.yAt(100f, 0f, 100f, 100f, 0f), 0.001f)
        assertEquals(50f, SparklineScaler.yAt(50f, 0f, 100f, 100f, 0f), 0.001f)
    }

    @Test
    fun yAt_respectsPadding() {
        assertEquals(96f, SparklineScaler.yAt(0f, 0f, 100f, 100f, 4f), 0.001f)
        assertEquals(4f, SparklineScaler.yAt(100f, 0f, 100f, 100f, 4f), 0.001f)
    }
}
