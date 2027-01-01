package com.vision.kiosk.ui

import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup

/**
 * Yan ray (topBar) katmanı açık/kapalı iken modal erişilebilirlik, odak yalıtımı,
 * otomatik gizleme zamanlayıcısı ve klavye/D-pad olay sınıflandırma politikaları.
 */
object SideRailAccessibilityPolicy {

    data class ModalViewState(
        val contentImportantForAccessibility: Int,
        val contentDescendantFocusability: Int,
        val railImportantForAccessibility: Int,
        val railDescendantFocusability: Int,
        val railInteractive: Boolean,
        val scrimImportantForAccessibility: Int,
        val scrimInteractive: Boolean,
        val handleImportantForAccessibility: Int,
        val handleInteractive: Boolean
    )

    enum class OpenRailKeyAction {
        NONE,
        REFRESH_AUTO_HIDE,
        CLOSE_RAIL,
        CONSUME_ONLY
    }

    private val NAVIGATION_KEY_CODES = setOf(
        KeyEvent.KEYCODE_DPAD_UP,
        KeyEvent.KEYCODE_DPAD_DOWN,
        KeyEvent.KEYCODE_DPAD_LEFT,
        KeyEvent.KEYCODE_DPAD_RIGHT,
        KeyEvent.KEYCODE_DPAD_CENTER,
        KeyEvent.KEYCODE_TAB,
        KeyEvent.KEYCODE_ENTER,
        KeyEvent.KEYCODE_NUMPAD_ENTER,
        KeyEvent.KEYCODE_SPACE,
        KeyEvent.KEYCODE_MOVE_HOME,
        KeyEvent.KEYCODE_MOVE_END,
        KeyEvent.KEYCODE_PAGE_UP,
        KeyEvent.KEYCODE_PAGE_DOWN
    )

    fun modalStateFor(isRailOpen: Boolean): ModalViewState = if (isRailOpen) {
        ModalViewState(
            contentImportantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS,
            contentDescendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS,
            railImportantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO,
            railDescendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS,
            railInteractive = true,
            scrimImportantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES,
            scrimInteractive = true,
            handleImportantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO,
            handleInteractive = false
        )
    } else {
        ModalViewState(
            contentImportantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO,
            contentDescendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS,
            railImportantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS,
            railDescendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS,
            railInteractive = false,
            scrimImportantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO,
            scrimInteractive = false,
            handleImportantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO,
            handleInteractive = true
        )
    }

    /**
     * TalkBack dokunmatik keşif aktifse otomatik gizlemeyi duraklatır (`null` döner).
     * Aksi halde sistemin önerdiği erişilebilirlik süresini (API 29+) en az [baseTimeoutMs] olacak şekilde uygular.
     */
    fun resolveAutoHideDelayMs(
        baseTimeoutMs: Long,
        touchExplorationEnabled: Boolean,
        recommendedTimeoutMs: Long?
    ): Long? {
        if (touchExplorationEnabled) return null
        val candidate = recommendedTimeoutMs ?: baseTimeoutMs
        return candidate.coerceAtLeast(baseTimeoutMs)
    }

    fun classifyOpenRailKeyEvent(
        isRailOpen: Boolean,
        keyCode: Int,
        action: Int,
        repeatCount: Int = 0
    ): OpenRailKeyAction {
        if (!isRailOpen) return OpenRailKeyAction.NONE
        if (keyCode == KeyEvent.KEYCODE_ESCAPE) {
            return when {
                action == KeyEvent.ACTION_DOWN && repeatCount == 0 -> OpenRailKeyAction.CLOSE_RAIL
                action == KeyEvent.ACTION_DOWN || action == KeyEvent.ACTION_UP -> OpenRailKeyAction.CONSUME_ONLY
                else -> OpenRailKeyAction.NONE
            }
        }
        if (action == KeyEvent.ACTION_DOWN && keyCode in NAVIGATION_KEY_CODES) {
            return OpenRailKeyAction.REFRESH_AUTO_HIDE
        }
        return OpenRailKeyAction.NONE
    }

    fun shouldRestorePreviousFocus(
        hasPreviousFocus: Boolean,
        isAttachedToWindow: Boolean,
        isShown: Boolean
    ): Boolean = hasPreviousFocus && isAttachedToWindow && isShown
}
