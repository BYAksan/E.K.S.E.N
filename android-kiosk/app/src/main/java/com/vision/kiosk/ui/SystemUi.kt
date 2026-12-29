package com.vision.kiosk.ui

import android.app.Activity
import android.content.pm.ActivityInfo
import android.os.Build
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat

/** Tam ekran immersive sticky sistem çubukları (API 30+ ve eski API fallback). */
object SystemUi {

    /** 180° ters tercihi açıkken reverseLandscape, değilse landscape döner. */
    fun orientationFor(flipped180: Boolean): Int =
        if (flipped180) ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE
        else ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE

    /** Mevcut yön hedefle eşleşmiyorsa programmatic olarak uygular. */
    fun applyOrientation(activity: Activity, flipped180: Boolean) {
        val target = orientationFor(flipped180)
        if (activity.requestedOrientation != target) activity.requestedOrientation = target
    }

    fun applyImmersive(activity: Activity) {
        WindowCompat.setDecorFitsSystemWindows(activity.window, false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val controller = activity.window.insetsController
            controller?.hide(WindowInsets.Type.systemBars())
            controller?.systemBarsBehavior =
                WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        } else {
            @Suppress("DEPRECATION")
            activity.window.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                    View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        }
    }

    /**
     * Android 14 edge-to-edge modunda legacy `adjustResize` yerine `WindowInsetsCompat.Type.ime()`
     * alt boşluğunu uygular; orijinal padding korunur ve klavye kapandığında geri yüklenir.
     */
    fun applyImePadding(
        target: View,
        onImeVisibleChanged: ((Boolean) -> Unit)? = null
    ) {
        val baseLeft = target.paddingLeft
        val baseTop = target.paddingTop
        val baseRight = target.paddingRight
        val baseBottom = target.paddingBottom
        var lastVisible: Boolean? = null

        ViewCompat.setOnApplyWindowInsetsListener(target) { view, insets ->
            val imeInsets = insets.getInsets(WindowInsetsCompat.Type.ime())
            val imeBottom = imeInsets.bottom.coerceAtLeast(0)
            val isVisible = insets.isVisible(WindowInsetsCompat.Type.ime()) || imeBottom > 0
            view.setPadding(baseLeft, baseTop, baseRight, baseBottom + imeBottom)
            if (lastVisible != isVisible) {
                lastVisible = isVisible
                onImeVisibleChanged?.invoke(isVisible)
            }
            insets
        }
        ViewCompat.requestApplyInsets(target)
    }
}
