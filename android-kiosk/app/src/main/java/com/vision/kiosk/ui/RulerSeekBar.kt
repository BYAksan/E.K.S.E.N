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
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 3.5f * d
        strokeCap = Paint.Cap.ROUND
    }

    override fun onDraw(canvas: Canvas) {
        val step = 7.5f * d
        val left = paddingLeft.toFloat()
        val count = ((width - paddingLeft - paddingRight) / step).toInt()
        if (count < 2 || max <= 0) return
        val filled = Math.round(count * progress / max.toFloat())
        val on = progressTintList?.defaultColor ?: ThemeRes.color(context, R.attr.visionTextPrimary)
        val off = ThemeRes.color(context, R.attr.visionBorderColor)
        val cy = height / 2f
        for (i in 0 until count) {
            paint.color = if (i < filled) on else off
            paint.alpha = if (i < filled || progressTintList == null) 255 else 80
            val x = left + i * step + 2 * d
            canvas.drawLine(x, cy - 9 * d, x, cy + 9 * d, paint)
        }
    }
}
