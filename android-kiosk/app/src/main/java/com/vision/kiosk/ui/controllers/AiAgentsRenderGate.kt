package com.vision.kiosk.ui.controllers

/**
 * `AI` sekmesi ve `AiAgentsPane` için görünürlük/aktiflik koruması (saf Kotlin).
 */
object AiAgentsRenderGate {

    /**
     * Ajan listesi güncellendiğinde yalnızca `AI` sekmesi görünürse ve sohbet detay ekranı
     * kapalıysa ajan kartları hemen yeniden çizilir.
     */
    fun shouldRenderOnAgentsChanged(isTabVisible: Boolean, detailOpen: Boolean): Boolean =
        isTabVisible && !detailOpen
}

/**
 * `AiAgentsPane` aktiflik ve tema rengi durum makinesi (saf Kotlin).
 * Sekme gizliyken gelen `tint()` çağrıları renk alanlarını güncelleyip önbelleği geçersiz kılar,
 * ancak `render()` çağrısını panel tekrar aktif olana kadar erteler.
 */
class AiAgentsPaneState {

    data class TintAction(
        val changed: Boolean,
        val shouldRender: Boolean
    )

    var active: Boolean = false
        private set

    var primary: Int = 0
        private set

    var muted: Int = 0
        private set

    private var tintInitialized: Boolean = false

    fun onStart() {
        active = true
    }

    fun onStop() {
        active = false
    }

    fun onTint(primaryColor: Int, mutedColor: Int): TintAction {
        if (tintInitialized && primary == primaryColor && muted == mutedColor) {
            return TintAction(changed = false, shouldRender = false)
        }
        primary = primaryColor
        muted = mutedColor
        tintInitialized = true
        return TintAction(changed = true, shouldRender = active)
    }
}
