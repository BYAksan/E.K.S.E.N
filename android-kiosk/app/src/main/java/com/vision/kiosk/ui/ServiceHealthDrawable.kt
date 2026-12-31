package com.vision.kiosk.ui

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.Drawable
import com.vision.kiosk.util.ServiceHealth

/**
 * Homelab servis durumlarını renkten bağımsız üç farklı geometrik şekille çizer:
 * - [ServiceHealth.RUNNING]: dolu daire
 * - [ServiceHealth.WARNING]: dolu üçgen
 * - [ServiceHealth.DOWN]: boş halka
 *
 * `draw()` içinde sıfır bellek tahsisi: [Paint] ve [Path] önceden ayrılır.
 */
class ServiceHealthDrawable(
    val health: ServiceHealth,
    color: Int,
    private val strokePx: Float
) : Drawable() {

    enum class IndicatorShape { FILLED_CIRCLE, TRIANGLE, HOLLOW_RING }

    val shape: IndicatorShape = shapeFor(health)

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        this.color = color
    }

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = strokePx
        this.color = color
    }

    private val trianglePath = Path()

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        if (shape == IndicatorShape.TRIANGLE) {
            val l = bounds.left.toFloat()
            val t = bounds.top.toFloat()
            val r = bounds.right.toFloat()
            val b = bounds.bottom.toFloat()
            val cx = (l + r) / 2f
            val inset = (r - l) * 0.06f
            trianglePath.reset()
            trianglePath.moveTo(cx, t + inset)
            trianglePath.lineTo(r - inset, b - inset)
            trianglePath.lineTo(l + inset, b - inset)
            trianglePath.close()
        }
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        val cx = b.exactCenterX()
        val cy = b.exactCenterY()
        val radius = minOf(b.width(), b.height()) / 2f
        when (shape) {
            IndicatorShape.FILLED_CIRCLE -> canvas.drawCircle(cx, cy, radius, fillPaint)
            IndicatorShape.TRIANGLE -> canvas.drawPath(trianglePath, fillPaint)
            IndicatorShape.HOLLOW_RING -> {
                val ringRadius = (radius - strokePx / 2f).coerceAtLeast(0f)
                canvas.drawCircle(cx, cy, ringRadius, strokePaint)
            }
        }
    }

    override fun setAlpha(alpha: Int) {
        fillPaint.alpha = alpha
        strokePaint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        fillPaint.colorFilter = colorFilter
        strokePaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    companion object {
        fun shapeFor(health: ServiceHealth): IndicatorShape = when (health) {
            ServiceHealth.RUNNING -> IndicatorShape.FILLED_CIRCLE
            ServiceHealth.WARNING -> IndicatorShape.TRIANGLE
            ServiceHealth.DOWN -> IndicatorShape.HOLLOW_RING
        }

        fun contentDescription(serviceName: String, stateLabel: String): String =
            "$serviceName: $stateLabel"
    }
}
