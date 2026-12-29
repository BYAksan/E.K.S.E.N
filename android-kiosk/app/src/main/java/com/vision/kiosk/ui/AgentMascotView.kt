package com.vision.kiosk.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import com.vision.kiosk.model.AgentState
import kotlin.math.min

/**
 * Bir ajanın karakteri: Claude için turuncu "Alev", Antigravity için havada duran
 * mavi "Kubbe". İkisi de bu projeye özgü çizimlerdir. Durum yazıyla değil yüz ifadesiyle
 * anlatılır. Karakterler sabittir; yalnız geri sayım halkası değiştikçe yeniden çizilir.
 */
class AgentMascotView(
    context: Context,
    private val antigravity: Boolean,
    private val state: AgentState,
    bodyColor: Int
) : View(context) {

    /** Tamamlanan karakterin çevresindeki halka bu ana doğru boşalır. */
    var removeAtMs: Long? = null
        set(value) {
            field = value
            invalidate()
        }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()
    private val box = RectF()
    private val color = if (state == AgentState.ERROR) blend(bodyColor, 0xFF8A8F98.toInt(), 0.45f) else bodyColor
    private val bodyShader: Shader = RadialGradient(
        -10f, -14f, 62f,
        intArrayOf(blend(color, Color.WHITE, 0.38f), color, blend(color, Color.BLACK, 0.28f)),
        floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP
    )

    override fun onDraw(canvas: Canvas) {
        val scale = min(width, height) / 100f
        canvas.save()
        canvas.translate(width / 2f, height / 2f)
        canvas.scale(scale, scale)
        drawTimerRing(canvas)
        drawShadow(canvas)
        canvas.save()
        if (antigravity) {
            canvas.translate(0f, -3f) // yerçekimsiz: hep havada
            drawDome(canvas)
            drawFace(canvas, -8f)
        } else {
            drawFlame(canvas)
            drawFace(canvas, 0f)
        }
        canvas.restore()
        drawExtras(canvas)
        drawLed(canvas)
        canvas.restore()
    }

    /** Sol üstteki durum ışığı: yeşil çalışıyor, sarı seni bekliyor, kırmızı hata, gri bitti. */
    private fun drawLed(canvas: Canvas) {
        val led = when (state) {
            AgentState.WORKING -> 0xFF3DDC84.toInt()
            AgentState.WAITING, AgentState.MAYBE_WAITING -> 0xFFFFC940.toInt()
            AgentState.ERROR -> 0xFFFF5252.toInt()
            AgentState.DONE -> 0xFF8A94A6.toInt()
        }
        fill.shader = null
        if (state != AgentState.DONE) { // sönmüş ışığın halesi olmaz
            fill.color = withAlpha(led, 60)
            canvas.drawCircle(-43f, -42f, 7f, fill)
        }
        fill.color = led
        canvas.drawCircle(-43f, -42f, 4.5f, fill)
    }

    private fun drawShadow(canvas: Canvas) {
        val half = if (antigravity) 22f else 24f
        fill.shader = null
        fill.color = 0x40000000
        box.set(-half, 36f, half, 42f)
        canvas.drawOval(box, fill)
    }

    /** Ucu kıvrık bir alev; altında sıcak renkli iç ışık. Kubbeyle ateş ve su gibi eş durur. */
    private fun drawFlame(canvas: Canvas) {
        path.reset()
        path.moveTo(5f, -42f)
        path.cubicTo(3f, -30f, 30f, -18f, 30f, 6f)
        path.cubicTo(30f, 25f, 17f, 33f, 0f, 33f)
        path.cubicTo(-17f, 33f, -30f, 25f, -30f, 6f)
        path.cubicTo(-30f, -8f, -22f, -15f, -18f, -22f)
        path.cubicTo(-15f, -14f, -12f, -12f, -8f, -12f)
        path.cubicTo(-12f, -26f, -4f, -36f, 5f, -42f)
        path.close()
        fill.color = Color.BLACK // gölgenin saydamlığı gövdeye geçmesin
        fill.shader = bodyShader
        canvas.drawPath(path, fill)
        fill.shader = null

        path.reset()
        path.moveTo(0f, 32f)
        path.cubicTo(-11f, 32f, -18f, 27f, -18f, 19f)
        path.cubicTo(-12f, 24f, -6f, 20f, 0f, 20f)
        path.cubicTo(6f, 20f, 12f, 24f, 18f, 19f)
        path.cubicTo(18f, 27f, 11f, 32f, 0f, 32f)
        path.close()
        fill.color = withAlpha(blend(color, 0xFFFFD27A.toInt(), 0.65f), 217)
        canvas.drawPath(path, fill)

        fill.color = 0x55FFFFFF
        box.set(-23f, -6f, -13f, 2f)
        canvas.drawOval(box, fill)
    }

    /** Kemer biçimli, altı dalgalı bir kubbe; çevresinde bir uydu dolanır. */
    private fun drawDome(canvas: Canvas) {
        path.reset()
        path.moveTo(-30f, 24f)
        path.cubicTo(-30f, -12f, -17f, -34f, 0f, -34f)
        path.cubicTo(17f, -34f, 30f, -12f, 30f, 24f)
        path.quadTo(24f, 34f, 17f, 25f)
        path.cubicTo(9f, 14f, -9f, 14f, -17f, 25f)
        path.quadTo(-24f, 34f, -30f, 24f)
        path.close()
        fill.color = Color.BLACK // gölgenin saydamlığı gövdeye geçmesin
        fill.shader = bodyShader
        canvas.drawPath(path, fill)
        fill.shader = null
        fill.color = 0x55FFFFFF
        box.set(-17f, -26f, -7f, -18f)
        canvas.drawOval(box, fill)
    }

    /** İki karakterin ortak yüzü; [eyeY] gözlerin yüksekliği. */
    private fun drawFace(canvas: Canvas, eyeY: Float) {
        val mouthY = eyeY + 13f
        line.shader = null
        line.color = INK
        line.strokeWidth = 3f
        fill.shader = null

        for (side in intArrayOf(-1, 1)) {
            val x = side * 10f
            when {
                state == AgentState.DONE -> { // mutlu ^ ^
                    box.set(x - 5f, eyeY - 3f, x + 5f, eyeY + 7f)
                    canvas.drawArc(box, 200f, 140f, false, line)
                }
                state == AgentState.ERROR -> {
                    canvas.drawLine(x - 4f, eyeY - 4f, x + 4f, eyeY + 4f, line)
                    canvas.drawLine(x - 4f, eyeY + 4f, x + 4f, eyeY - 4f, line)
                }
                else -> {
                    val wide = state == AgentState.WAITING
                    val rx = if (wide) 6.2f else 4.4f
                    val ry = if (wide) 7.2f else if (state == AgentState.MAYBE_WAITING) 3.6f else 5.2f
                    fill.color = INK
                    box.set(x - rx, eyeY - ry, x + rx, eyeY + ry)
                    canvas.drawOval(box, fill)
                    fill.color = Color.WHITE
                    canvas.drawCircle(x + 1.6f, eyeY - ry * 0.4f, if (wide) 2.4f else 1.5f, fill)
                }
            }
            if (state == AgentState.DONE || state == AgentState.WAITING) { // yanak
                fill.color = 0x66FF6B6B
                box.set(side * 19f - 4.5f, mouthY - 6f, side * 19f + 4.5f, mouthY)
                canvas.drawOval(box, fill)
            }
        }

        when (state) {
            AgentState.DONE -> {
                fill.color = INK
                box.set(-8f, mouthY - 9f, 8f, mouthY + 5f)
                canvas.drawArc(box, 0f, 180f, true, fill)
            }
            AgentState.WAITING -> {
                fill.color = INK
                canvas.drawCircle(0f, mouthY + 1f, 3.6f, fill)
            }
            AgentState.ERROR -> {
                path.reset()
                path.moveTo(-8f, mouthY + 2f)
                path.quadTo(-4f, mouthY - 3f, 0f, mouthY + 1f)
                path.quadTo(4f, mouthY + 5f, 8f, mouthY)
                canvas.drawPath(path, line)
            }
            AgentState.MAYBE_WAITING -> canvas.drawLine(-4f, mouthY + 1f, 4f, mouthY - 1f, line)
            AgentState.WORKING -> {
                box.set(-5f, mouthY - 5f, 5f, mouthY + 2f)
                canvas.drawArc(box, 30f, 120f, false, line)
            }
        }
    }

    private fun drawExtras(canvas: Canvas) {
        fill.shader = null
        when (state) {
            AgentState.WORKING -> for (i in 0..2) { // yanında üç nokta: iş sürüyor
                fill.color = withAlpha(blend(color, Color.WHITE, 0.45f), 255 - i * 70)
                canvas.drawCircle(38f + i * 2f, -10f - i * 10f, 4f - i * 0.8f, fill)
            }
            AgentState.WAITING -> bubble(canvas, "?")
            AgentState.MAYBE_WAITING -> bubble(canvas, "…")
            AgentState.DONE -> SPARKLES.forEachIndexed { i, p -> sparkle(canvas, p.first, p.second, 6f - i) }
            AgentState.ERROR -> { // ter damlası
                fill.color = 0xFF9FD3FF.toInt()
                path.reset()
                path.moveTo(35f, -30f)
                path.quadTo(41f, -20f, 35f, -19f)
                path.quadTo(29f, -20f, 35f, -30f)
                canvas.drawPath(path, fill)
            }
        }
    }

    private fun bubble(canvas: Canvas, text: String) {
        canvas.save()
        canvas.translate(34f, -34f)
        fill.color = Color.WHITE
        canvas.drawCircle(0f, 0f, 13f, fill)
        canvas.drawCircle(-10f, 12f, 3.5f, fill)
        fill.color = INK
        fill.textAlign = Paint.Align.CENTER
        fill.textSize = 19f
        fill.isFakeBoldText = true
        canvas.drawText(text, 0f, if (text == "?") 7f else 3f, fill)
        canvas.restore()
    }

    private fun sparkle(canvas: Canvas, x: Float, y: Float, r: Float) {
        fill.color = 0xFFFFE39A.toInt()
        path.reset()
        path.moveTo(x, y - r)
        path.quadTo(x, y, x + r, y)
        path.quadTo(x, y, x, y + r)
        path.quadTo(x, y, x - r, y)
        path.quadTo(x, y, x, y - r)
        canvas.drawPath(path, fill)
    }

    private fun drawTimerRing(canvas: Canvas) {
        val end = removeAtMs ?: return
        val left = ((end - System.currentTimeMillis()) / DONE_TOTAL_MS).coerceIn(0f, 1f)
        line.shader = null
        line.strokeWidth = 3f
        box.set(-48f, -48f, 48f, 48f)
        line.color = withAlpha(color, 45)
        canvas.drawOval(box, line)
        line.color = color
        canvas.drawArc(box, -90f, 360f * left, false, line)
    }

    private companion object {
        const val DONE_TOTAL_MS = 300_000f
        const val INK = 0xFF1C1512.toInt()
        val SPARKLES = listOf(-38f to -26f, 39f to -14f, -34f to 18f)

        fun blend(from: Int, to: Int, amount: Float): Int = Color.rgb(
            (Color.red(from) + (Color.red(to) - Color.red(from)) * amount).toInt(),
            (Color.green(from) + (Color.green(to) - Color.green(from)) * amount).toInt(),
            (Color.blue(from) + (Color.blue(to) - Color.blue(from)) * amount).toInt()
        )

        fun withAlpha(color: Int, alpha: Int): Int =
            Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))
    }
}
