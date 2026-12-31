package com.vision.kiosk.ui

import android.content.Context
import android.util.TypedValue
import android.view.View
import android.widget.TextView
import kotlin.math.roundToInt

/**
 * Programatik oluşturulan etkileşimli görünümler için ortak erişilebilirlik,
 * görsel geri bildirim ve tipografi alt sınırı yardımcıları.
 */
object UiKit {
    const val MIN_TOUCH_TARGET_DP = 48
    const val MIN_TEXT_SIZE_SP = 12f

    fun enforceMinTouchTargetDp(dp: Int, minDp: Int = MIN_TOUCH_TARGET_DP): Int =
        dp.coerceAtLeast(minDp)

    fun enforceMinTextSizeSp(sp: Float): Float =
        sp.coerceAtLeast(MIN_TEXT_SIZE_SP)
}

fun Context.dpToPx(dp: Int): Int =
    (dp * resources.displayMetrics.density).roundToInt()

fun Context.dpToPx(dp: Float): Int =
    (dp * resources.displayMetrics.density).roundToInt()

/**
 * Görünümün dokunma hedefini en az [UiKit.MIN_TOUCH_TARGET_DP] (48dp) olacak şekilde ayarlar.
 */
fun <T : View> T.applyMinTouchTarget(
    minWidthDp: Int = UiKit.MIN_TOUCH_TARGET_DP,
    minHeightDp: Int = UiKit.MIN_TOUCH_TARGET_DP
): T {
    val minWidthPx = context.dpToPx(UiKit.enforceMinTouchTargetDp(minWidthDp))
    val minHeightPx = context.dpToPx(UiKit.enforceMinTouchTargetDp(minHeightDp))
    minimumWidth = maxOf(minimumWidth, minWidthPx)
    minimumHeight = maxOf(minimumHeight, minHeightPx)
    if (this is TextView) {
        minWidth = maxOf(minWidth, minWidthPx)
        minHeight = maxOf(minHeight, minHeightPx)
    }
    return this
}

/**
 * Etkileşimli programatik görünümlere 48dp dokunma hedefi, tıklanabilirlik/odaklanabilirlik
 * ve tema uyumlu ön plan dalga/odak geri bildirimi uygular.
 */
fun <T : View> T.applyInteractiveControl(
    enabled: Boolean = true,
    minWidthDp: Int = UiKit.MIN_TOUCH_TARGET_DP,
    minHeightDp: Int = UiKit.MIN_TOUCH_TARGET_DP,
    clipToBackgroundOutline: Boolean = false,
    borderless: Boolean = false
): T {
    applyMinTouchTarget(minWidthDp = minWidthDp, minHeightDp = minHeightDp)
    isEnabled = enabled
    isClickable = enabled
    isFocusable = enabled
    ThemeRes.applyInteractiveForeground(
        this,
        clipToBackgroundOutline = clipToBackgroundOutline,
        borderless = borderless
    )
    return this
}

/**
 * Metin boyutunu [UiKit.MIN_TEXT_SIZE_SP] (12sp) alt sınırının altına düşmeyecek şekilde ayarlar.
 */
fun <T : TextView> T.applyMinTextSize(sizeSp: Float): T {
    setTextSize(TypedValue.COMPLEX_UNIT_SP, UiKit.enforceMinTextSizeSp(sizeSp))
    return this
}
