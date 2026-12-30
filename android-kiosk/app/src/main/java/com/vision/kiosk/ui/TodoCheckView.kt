package com.vision.kiosk.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View

/**
 * To-do satırlarının yuvarlak işareti. Boşken halka, işaretliyken dolu daire.
 * Renkler [setBoxColor] / [setFillColor] ile dışarıdan verilir.
 */
class TodoCheckView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density: Float = resources.displayMetrics.density

    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.8f * density
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    var checked: Boolean = false
        set(value) {
            field = value
            invalidate()
        }

    fun setBoxColor(color: Int) {
        boxPaint.color = color
        invalidate()
    }

    fun setFillColor(color: Int) {
        fillPaint.color = color
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val radius = minOf(width, height) / 2f - boxPaint.strokeWidth / 2f
        canvas.drawCircle(width / 2f, height / 2f, radius, if (checked) fillPaint else boxPaint)
    }
}
