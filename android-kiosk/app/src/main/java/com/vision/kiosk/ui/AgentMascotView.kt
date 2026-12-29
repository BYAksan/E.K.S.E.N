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
 * Bir ajanın karakteri: Claude için turuncu piksel "Kıvılcım", Antigravity için havada duran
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
        if (antigravity) {
            canvas.save()
            canvas.translate(0f, -3f) // yerçekimsiz: hep havada
            drawDome(canvas)
            drawFace(canvas)
            canvas.restore()
        } else {
            drawPixelSpark(canvas)
        }
        drawExtras(canvas)
        canvas.restore()
    }

    private fun drawShadow(canvas: Canvas) {
        val half = if (antigravity) 22f else 24f
        fill.shader = null
        fill.color = 0x40000000
        box.set(-half, 36f, half, 42f)
        canvas.drawOval(box, fill)
    }

    /** 14x14 ızgarada piksel karakter: tepesinde kıvılcım, altında iki ayak. */
    private fun drawPixelSpark(canvas: Canvas) {
        fill.shader = null
        val light = blend(color, Color.WHITE, 0.3f)
        val dark = blend(color, Color.BLACK, 0.25f)
        SPARK.forEachIndexed { row, cells ->
            cells.forEachIndexed { column, cell ->
                if (cell != '.') {
                    fill.color = when (cell) { '+' -> light; '-' -> dark; else -> color }
                    pixel(canvas, column, row)
                }
            }
        }
        drawPixelFace(canvas)
        fill.isAntiAlias = true
    }

    private fun pixel(canvas: Canvas, column: Int, row: Int) {
        fill.isAntiAlias = false // pikseller arasında ek yeri görünmesin
        val x = -35f + column * CELL
        val y = -36f + row * CELL
        // Kareler arasında ince çizgi kalmasın diye hafif taşırılır.
        canvas.drawRect(x, y, x + CELL + 0.15f, y + CELL + 0.15f, fill)
    }

    private fun pixels(canvas: Canvas, vararg cells: Pair<Int, Int>) =
        cells.forEach { (column, row) -> pixel(canvas, column, row) }

    private fun drawPixelFace(canvas: Canvas) {
        fill.color = INK
        for (x in intArrayOf(4, 8)) { // iki gözün sol sütunu
            when (state) {
                AgentState.DONE, AgentState.ERROR -> strokeEye(canvas, if (x < 7) -10f else 10f)
                AgentState.WAITING -> pixels(canvas, x to 5, x + 1 to 5, x to 6, x + 1 to 6, x to 7, x + 1 to 7)
                AgentState.MAYBE_WAITING -> pixels(canvas, x to 6, x + 1 to 6)
                AgentState.WORKING -> pixels(canvas, x to 6, x + 1 to 6, x to 7, x + 1 to 7)
            }
        }
        when (state) {
            AgentState.DONE -> pixels(canvas, 5 to 9, 6 to 9, 7 to 9, 8 to 9, 6 to 10, 7 to 10)
            AgentState.WAITING -> pixels(canvas, 6 to 9, 7 to 9, 6 to 10, 7 to 10)
            AgentState.ERROR -> pixels(canvas, 5 to 10, 6 to 9, 7 to 9, 8 to 10)
            AgentState.MAYBE_WAITING, AgentState.WORKING -> pixels(canvas, 6 to 9, 7 to 9)
        }
        if (state == AgentState.DONE || state == AgentState.WAITING) { // yanak
            fill.color = 0x99FF6B6B.toInt()
            pixels(canvas, 3 to 8, 10 to 8)
        }
    }

    /** Gülen ^ ve hata X gözleri küçük piksellerle okunmuyor; düz çizgiyle çizilir. */
    private fun strokeEye(canvas: Canvas, cx: Float) {
        line.shader = null
        line.color = INK
        line.strokeWidth = 3.5f
        line.strokeCap = Paint.Cap.SQUARE
        if (state == AgentState.DONE) {
            path.reset()
            path.moveTo(cx - 5f, -1f)
            path.lineTo(cx, -6f)
            path.lineTo(cx + 5f, -1f)
            canvas.drawPath(path, line)
        } else {
            canvas.drawLine(cx - 4f, -8f, cx + 4f, 0f, line)
            canvas.drawLine(cx - 4f, 0f, cx + 4f, -8f, line)
        }
        line.strokeCap = Paint.Cap.ROUND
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

    /** Antigravity'nin yüzü. */
    private fun drawFace(canvas: Canvas) {
        val eyeY = -8f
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
        const val CELL = 5f
        val SPARK = listOf(
            "......++......",
            ".......+......",
            "...++++++++...",
            "..++++++++++..",
            ".oooooooooooo.",
            ".oooooooooooo.",
            ".oooooooooooo.",
            ".oooooooooooo.",
            ".oooooooooooo.",
            ".oooooooooooo.",
            "..oooooooooo..",
            "...--------...",
            "...--....--...",
            "...--....--...",
        )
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
