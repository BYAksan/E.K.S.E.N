package com.vision.kiosk.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import com.vision.kiosk.model.VisionTheme

/**
 * Ayna sahnesi: zemini background'dur, zengin stilde üstüne hareketli katman çizilir.
 * Yeni kare yalnız çizildikçe istenir; görünmeyince (başka sekme, ekran kapalı,
 * gece) döngü kendiliğinden durur.
 */
class SceneView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    private var motion: SceneMotion? = null

    var theme: VisionTheme? = null
        set(value) {
            if (field == value) return
            field = value
            motion = value?.let { SceneMotion(it) }
            invalidate()
        }

    override fun onDraw(canvas: Canvas) {
        val current = motion ?: return
        canvas.save()
        canvas.scale(width / 1006f, height / 601f)
        current.draw(canvas, (SystemClock.uptimeMillis() % LOOP_MILLIS) / 1000f)
        canvas.restore()
        // Her ekran yenilemesinde bir kare; araya giren çizimler aynı kareye birleşir.
        if (ValueAnimator.areAnimatorsEnabled() && isShown) postInvalidateOnAnimation()
    }

    private companion object {
        const val LOOP_MILLIS = 3_600_000L
    }
}
