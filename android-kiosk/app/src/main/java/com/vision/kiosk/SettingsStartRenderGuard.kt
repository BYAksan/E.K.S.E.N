package com.vision.kiosk

/**
 * `onCreate()` sonrası hemen gelen ilk `onStart()` çağrısında çift çizimi engeller;
 * `onStop()` ardından tekrar `onStart()` gelince yenilemeye izin verir.
 */
internal class SettingsStartRenderGuard {
    private var needsRenderOnStart = false

    fun onCreateRendered() {
        needsRenderOnStart = false
    }

    fun onStop() {
        needsRenderOnStart = true
    }

    fun shouldRenderOnStart(): Boolean {
        if (!needsRenderOnStart) return false
        needsRenderOnStart = false
        return true
    }
}
