package com.vision.kiosk

import com.vision.kiosk.util.NotificationPriority
import com.vision.kiosk.util.NotificationPriority.PriorityLevel
import org.junit.Assert.assertEquals
import org.junit.Test

class NotificationPriorityTest {

    @Test
    fun classify_criticalVariants_returnsCritical() {
        for (raw in listOf("critical", "CRITICAL", " Kritik ", "kritik", "Kritik", "urgent", "URGENT")) {
            assertEquals("'$raw' CRITICAL olmalı", PriorityLevel.CRITICAL, NotificationPriority.classify(raw))
        }
    }

    @Test
    fun classify_highVariants_returnsHigh() {
        for (raw in listOf("high", "HIGH", " important ", "önemli", "ÖNEMLİ", "warn", "Warn")) {
            assertEquals("'$raw' HIGH olmalı", PriorityLevel.HIGH, NotificationPriority.classify(raw))
        }
    }

    @Test
    fun classify_normalAndUnknown_returnsNormal() {
        for (raw in listOf("normal", "info", "low", "", "   ", "something-else")) {
            assertEquals("'$raw' NORMAL olmalı", PriorityLevel.NORMAL, NotificationPriority.classify(raw))
        }
    }

    @Test
    fun classify_null_returnsNormal() {
        assertEquals(PriorityLevel.NORMAL, NotificationPriority.classify(null))
    }
}
