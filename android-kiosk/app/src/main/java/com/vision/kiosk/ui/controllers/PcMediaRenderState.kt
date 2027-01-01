package com.vision.kiosk.ui.controllers

/**
 * `PC_MEDIA` sekmesinin görünürlük korumalı çizim, tema, eşleştirme ve gece saati
 * karar mantığı (saf Kotlin).
 *
 * Sekme gizliyken gelen olaylar yalnızca kirli bayrakları ve son gece saati metnini
 * günceller; sekme görünür hale geldiğinde tüm bekleyen değişiklikler tek bir çizim
 * geçişinde uygulanır.
 */
class PcMediaRenderState {

    data class ShownAction(
        val applyTheme: Boolean,
        val nightClockTextToApply: String?,
        val renderAll: Boolean
    )

    var isTabVisible: Boolean = false
        private set

    var nightActive: Boolean = false
        private set

    var pendingRender: Boolean = false
        private set

    var pendingTheme: Boolean = false
        private set

    var pendingPairingRefresh: Boolean = false
        private set

    var lastNightClockText: String? = null
        private set

    var appliedNightClockText: String? = null
        private set

    /**
     * `updateState()` yeni veri sakladıktan sonra çağrılır.
     * Sekme görünürse hemen `renderAll()` yapılması için `true`, gizliyse `pendingRender = true`
     * yapıp `false` döner.
     */
    fun onStateUpdated(): Boolean {
        if (!isTabVisible) {
            pendingRender = true
            return false
        }
        pendingRender = false
        pendingPairingRefresh = false
        return true
    }

    /**
     * `refreshPairingInfo()` çağrıldığında çalışır.
     * Sekme görünürse `renderPairingCard()` için `true`, gizliyse `pendingPairingRefresh = true`
     * yapıp `false` döner.
     */
    fun onPairingRefreshRequested(): Boolean {
        if (!isTabVisible) {
            pendingPairingRefresh = true
            return false
        }
        pendingPairingRefresh = false
        return true
    }

    /**
     * `applyNightMode()` çağrıldığında çalışır.
     * Değer değişmediyse ve bekleyen tema yoksa `false` döner (gereksiz yeniden çizimi önler).
     * Sekme gizliyse `pendingTheme = true` işaretleyip `false` döner.
     */
    fun onNightModeChanged(enabled: Boolean): Boolean {
        val changed = nightActive != enabled
        nightActive = enabled
        if (!changed && !pendingTheme) return false
        if (!isTabVisible) {
            pendingTheme = true
            return false
        }
        pendingTheme = false
        pendingRender = false
        pendingPairingRefresh = false
        return true
    }

    fun onThemeApplied() {
        pendingTheme = false
    }

    /**
     * `updateNightClock()` çağrıldığında son saat metnini saklar.
     * Sekme gizliyse veya metin son uygulanan saat metniyle aynıysa `false` döner.
     */
    fun onNightClockUpdated(timeText: String): Boolean {
        lastNightClockText = timeText
        if (!isTabVisible || appliedNightClockText == timeText) {
            return false
        }
        appliedNightClockText = timeText
        return true
    }

    /**
     * Sekme görünür olduğunda bekleyen tema, gece saati ve çizim işlemlerini tek geçişte
     * planlar ve tüm kirli bayrakları sıfırlar.
     */
    fun onTabShown(): ShownAction {
        val wasVisible = isTabVisible
        isTabVisible = true

        val shouldApplyTheme = pendingTheme
        val clockToApply = lastNightClockText?.takeIf { it != appliedNightClockText }
        if (clockToApply != null) {
            appliedNightClockText = clockToApply
        }
        val shouldRender = !wasVisible || pendingRender || pendingTheme || pendingPairingRefresh

        pendingTheme = false
        pendingRender = false
        pendingPairingRefresh = false

        return ShownAction(
            applyTheme = shouldApplyTheme,
            nightClockTextToApply = clockToApply,
            renderAll = shouldRender
        )
    }

    fun onTabHidden() {
        isTabVisible = false
    }
}
