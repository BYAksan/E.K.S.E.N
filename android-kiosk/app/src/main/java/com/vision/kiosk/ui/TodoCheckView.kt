package com.vision.kiosk.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import com.vision.kiosk.R

/**
 * To-do satırları için özel checkbox. Kare köşeli kutu çizer; işaretliyken
 * kutuyu doldurur ve tik çizer. Tema renkleri [setBoxColor] / [setFillColor]
 * ile dışarıdan verilir; başlangıç değerleri tema niteliklerinden gelir.
 */
class TodoCheckView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density: Float = resources.displayMetrics.density

    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
        color = ThemeRes.color(context, R.attr.visionAccent)
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = ThemeRes.color(context, R.attr.visionAccent)
    }
    private val checkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.4f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = ThemeRes.color(context, R.attr.visionCheckIconColor)
    }

    private val rect = RectF()
    private val checkPath = Path()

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

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val size = (26 * density).toInt()
        setMeasuredDimension(
            resolveSize(size, widthMeasureSpec),
            resolveSize(size, heightMeasureSpec)
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val inset = boxPaint.strokeWidth / 2f + 1f * density
        rect.set(inset, inset, width - inset, height - inset)
        val radius = 6f * density
        if (checked) {
            canvas.drawRoundRect(rect, radius, radius, fillPaint)
            val cx = width / 2f
            val cy = height / 2f
            checkPath.reset()
            checkPath.moveTo(cx - 5f * density, cy + 0.5f * density)
            checkPath.lineTo(cx - 1.2f * density, cy + 4.2f * density)
            checkPath.lineTo(cx + 5.4f * density, cy - 4f * density)
            canvas.drawPath(checkPath, checkPaint)
        } else {
            canvas.drawRoundRect(rect, radius, radius, boxPaint)
        }
    }
}
