package com.vision.kiosk.ui

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.widget.FrameLayout

/**
 * Alt görünümlere giden dokunma olaylarını tüketmeden gözlemleyen hafif kapsayıcı.
 * Tam ekran HTML5 video katmanında oynatıcı kontrollerini bozmadan çıkış düğmesini
 * yeniden göstermek ve otomatik gizleme zamanlayıcısını sıfırlamak için kullanılır.
 */
class TouchObservingFrameLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    var onTouchObserved: (() -> Unit)? = null

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            onTouchObserved?.invoke()
        }
        return false
    }
}
