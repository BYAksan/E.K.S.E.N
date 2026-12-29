package com.vision.kiosk.util

/** Servis sağlık sınıfı (UI rozet rengi). */
enum class ServiceHealth { RUNNING, WARNING, DOWN }

/**
 * Sunucudan gelen `status` metnini sınıfa çevirir. Tanınmayan her değer
 * (boş dahil) `DOWN` sayılır — kiosk her zaman güvenli tarafta durur.
 */
object ServiceStatus {

    private val RUNNING_WORDS = setOf(
        "running", "active", "ok", "up", "healthy", "online", "pass", "started"
    )
    private val WARNING_WORDS = setOf(
        "warning", "warn", "degraded", "flapping", "restarting", "unhealthy"
    )

    fun classify(status: String): ServiceHealth {
        val s = status.trim().lowercase()
        return when {
            s in RUNNING_WORDS -> ServiceHealth.RUNNING
            s in WARNING_WORDS -> ServiceHealth.WARNING
            else -> ServiceHealth.DOWN
        }
    }
}
