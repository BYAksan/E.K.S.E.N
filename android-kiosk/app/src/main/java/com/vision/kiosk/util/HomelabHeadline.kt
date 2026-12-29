package com.vision.kiosk.util

/** Homelab ekranının tek satırlık özeti: en önemli sorun öne çıkar. Saf Kotlin. */
object HomelabHeadline {
    enum class Kind { DISK_FULL, HOT, RAM_FULL, SERVICE_DOWN, OK }

    fun of(diskPercent: Double, tempCritical: Boolean, ramPercent: Double, downServices: Int): Kind = when {
        diskPercent >= 90.0 -> Kind.DISK_FULL
        tempCritical -> Kind.HOT
        ramPercent >= 90.0 -> Kind.RAM_FULL
        downServices > 0 -> Kind.SERVICE_DOWN
        else -> Kind.OK
    }
}
