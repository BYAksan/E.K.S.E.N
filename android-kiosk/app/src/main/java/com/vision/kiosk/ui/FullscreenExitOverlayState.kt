package com.vision.kiosk.ui

/**
 * HTML5 tam ekran video çıkış düğmesinin görünürlük ve otomatik gizleme durum makinesi (saf Kotlin).
 * - Tam ekrana girildiğinde düğme görünür olur ve TalkBack kapalıysa zamanlayıcı planlanır.
 * - Ekrana dokunulduğunda düğme yeniden görünür ve zamanlayıcı sıfırlanır.
 * - TalkBack (dokunarak keşfetme) etkinse otomatik gizleme devre dışı bırakılır.
 * - Tam ekrandan çıkıldığında durum temizlenir ve bekleyen zamanlayıcı iptal edilir.
 */
class FullscreenExitOverlayState(
    val autoHideDelayMs: Long = DEFAULT_AUTO_HIDE_DELAY_MS
) {
    data class OverlayDecision(
        val buttonVisible: Boolean,
        val scheduleAutoHideDelayMs: Long?,
        val cancelPendingAutoHide: Boolean
    )

    var isFullscreenActive: Boolean = false
        private set

    var isExitButtonVisible: Boolean = false
        private set

    var isAutoHideScheduled: Boolean = false
        private set

    var scheduleGeneration: Int = 0
        private set

    fun onFullscreenEntered(touchExplorationEnabled: Boolean): OverlayDecision {
        isFullscreenActive = true
        return showButtonAndMaybeSchedule(touchExplorationEnabled)
    }

    fun onUserInteraction(touchExplorationEnabled: Boolean): OverlayDecision {
        if (!isFullscreenActive) {
            isExitButtonVisible = false
            isAutoHideScheduled = false
            return OverlayDecision(
                buttonVisible = false,
                scheduleAutoHideDelayMs = null,
                cancelPendingAutoHide = true
            )
        }
        return showButtonAndMaybeSchedule(touchExplorationEnabled)
    }

    fun onAutoHideTimeout(touchExplorationEnabled: Boolean): OverlayDecision {
        if (!isFullscreenActive) {
            isExitButtonVisible = false
            isAutoHideScheduled = false
            return OverlayDecision(
                buttonVisible = false,
                scheduleAutoHideDelayMs = null,
                cancelPendingAutoHide = true
            )
        }
        isAutoHideScheduled = false
        if (touchExplorationEnabled) {
            isExitButtonVisible = true
            return OverlayDecision(
                buttonVisible = true,
                scheduleAutoHideDelayMs = null,
                cancelPendingAutoHide = false
            )
        }
        isExitButtonVisible = false
        return OverlayDecision(
            buttonVisible = false,
            scheduleAutoHideDelayMs = null,
            cancelPendingAutoHide = false
        )
    }

    fun onFullscreenExited(): OverlayDecision {
        isFullscreenActive = false
        isExitButtonVisible = false
        isAutoHideScheduled = false
        return OverlayDecision(
            buttonVisible = false,
            scheduleAutoHideDelayMs = null,
            cancelPendingAutoHide = true
        )
    }

    private fun showButtonAndMaybeSchedule(touchExplorationEnabled: Boolean): OverlayDecision {
        isExitButtonVisible = true
        return if (touchExplorationEnabled) {
            isAutoHideScheduled = false
            OverlayDecision(
                buttonVisible = true,
                scheduleAutoHideDelayMs = null,
                cancelPendingAutoHide = true
            )
        } else {
            isAutoHideScheduled = true
            scheduleGeneration++
            OverlayDecision(
                buttonVisible = true,
                scheduleAutoHideDelayMs = autoHideDelayMs,
                cancelPendingAutoHide = true
            )
        }
    }

    companion object {
        const val DEFAULT_AUTO_HIDE_DELAY_MS: Long = 4_000L
    }
}
