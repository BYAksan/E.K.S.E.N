package com.vision.kiosk.util

import java.util.Locale

/**
 * AI bildirimlerinin önem derecesini çözer. Ham `priority` string'i
 * ([PriorityLevel]) seviyesine çevrilir; bilinmeyen/boş değerler
 * `NORMAL` sayılır — bildirim asla kaybolmaz.
 */
object NotificationPriority {

    enum class PriorityLevel { CRITICAL, HIGH, NORMAL }

    fun classify(priority: String?): PriorityLevel {
        // Türkçe İ/I katlamasını aş: her ikisini de düz "i"ye indirip ROOT ile büyüt.
        val key = priority?.trim()?.replace('İ', 'i')?.replace('I', 'i')?.lowercase(Locale.ROOT)
        return when (key) {
            "critical", "kritik", "urgent" -> PriorityLevel.CRITICAL
            "high", "important", "önemli", "warn" -> PriorityLevel.HIGH
            else -> PriorityLevel.NORMAL
        }
    }
}
