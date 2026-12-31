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
 * Yeni kare yaklaşık 30 fps (33 ms) aralıkla istenir; görünmeyince (başka sekme, ekran
 * kapalı, gece) veya pencereden ayrılınca bekleyen zamanlayıcı iptal edilir.
 */
class SceneView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    private var motion: SceneMotion? = null
    private val framePacer = SceneFramePacer()
    private val nextFrame = Runnable {
        if (motion != null && isShown && ValueAnimator.areAnimatorsEnabled()) {
            invalidate()
        }
    }

    var theme: VisionTheme? = null
        set(value) {
            if (field == value) return
            cancelScheduledFrame()
            field = value
            motion = value?.let { SceneMotion(it) }
            invalidate()
        }

    override fun onDraw(canvas: Canvas) {
        val current = motion ?: return
        val now = SystemClock.uptimeMillis()
        canvas.save()
        canvas.scale(width / SceneMotionMath.DESIGN_WIDTH, height / SceneMotionMath.DESIGN_HEIGHT)
        current.draw(canvas, (now % LOOP_MILLIS) / 1000f)
        canvas.restore()
        // Yaklaşık 30 fps sınırı; dışarıdan gelen erken invalidate() çağrıları döngüyü hızlandırmaz.
        if (ValueAnimator.areAnimatorsEnabled() && isShown) {
            val delay = framePacer.delayUntilNextFrame(now)
            removeCallbacks(nextFrame)
            postDelayed(nextFrame, delay)
        } else {
            cancelScheduledFrame()
        }
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != VISIBLE || !isShown) cancelScheduledFrame()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != VISIBLE) cancelScheduledFrame()
    }

    override fun onDetachedFromWindow() {
        cancelScheduledFrame()
        super.onDetachedFromWindow()
    }

    private fun cancelScheduledFrame() {
        removeCallbacks(nextFrame)
        framePacer.reset()
    }

    private companion object {
        const val LOOP_MILLIS = 3_600_000L
    }
}
