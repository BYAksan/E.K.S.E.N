package com.vision.kiosk.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.widget.SeekBar
import com.vision.kiosk.R

/**
 * Dokunma davranışı [SeekBar] ile aynı; görünümü Homelab'daki gibi çentik cetveli.
 * Renkler `progressTintList` verilmişse ondan (gece modu), yoksa temadan gelir.
 */
class RulerSeekBar @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    SeekBar(context, attrs) {

    private val d = resources.displayMetrics.density
    private val primaryColor = ThemeRes.color(context, R.attr.visionTextPrimary)
    private val trackOffColor = ThemeRes.color(context, R.attr.visionTrackOffColor)
    private val nightTrackColor = ThemeRes.color(context, R.attr.visionNightTrackColor)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 3.5f * d
        strokeCap = Paint.Cap.ROUND
    }

    var nightMode: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    override fun onDraw(canvas: Canvas) {
        val step = 7.5f * d
        val left = paddingLeft.toFloat()
        val count = ((width - paddingLeft - paddingRight) / step).toInt()
        if (count < 2 || max <= 0) return
        val filled = Math.round(count * progress / max.toFloat())
        val on = progressTintList?.defaultColor ?: primaryColor
        val off = if (nightMode) nightTrackColor else trackOffColor
        val cy = height / 2f
        paint.alpha = 255
        for (i in 0 until count) {
            paint.color = if (i < filled) on else off
            val x = left + i * step + 2 * d
            canvas.drawLine(x, cy - 9 * d, x, cy + 9 * d, paint)
        }
    }
}
