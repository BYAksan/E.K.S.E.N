package com.vision.kiosk.util

/** Sıcaklık eşik seviyesi (UI renk kararı). */
enum class TempLevel { NORMAL, HIGH, CRITICAL }

/**
 * İşlemci sıcaklığı eşikleri: `<65°C` normal, `65..79°C` yüksek,
 * `>=80°C` kritik.
 */
object TempThresholds {
    fun level(tempC: Double): TempLevel = when {
        tempC < 65.0 -> TempLevel.NORMAL
        tempC < 80.0 -> TempLevel.HIGH
        else -> TempLevel.CRITICAL
    }
}
