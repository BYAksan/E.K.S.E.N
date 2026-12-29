package com.vision.kiosk.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.view.View
import com.vision.kiosk.model.AgentState
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Bir ajanın canlı karakteri: Claude için turuncu "Kıvılcım", Antigravity için havada süzülen
 * mavi "Kubbe". İkisi de bu projeye özgü çizimlerdir. Durum yazıyla değil, yüz ifadesi ve
 * hareketle anlatılır. Yalnız ekranda çizildikçe kendini yeniler; görünmüyorken durur.
 */
class AgentMascotView(
    context: Context,
    private val antigravity: Boolean,
    private val state: AgentState,
    private val bodyColor: Int,
    private val seed: Int
) : View(context) {

    /** Tamamlanan karakterin çevresindeki halka bu ana doğru boşalır. */
    var removeAtMs: Long? = null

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
        val animate = ValueAnimator.areAnimatorsEnabled()
        // Her karakter kendi evresinde kıpırdar; hepsi aynı anda zıplamasın.
        val t = if (animate) (SystemClock.uptimeMillis() + abs(seed % 5000)) / 1000f else 0f
        val scale = min(width, height) / 100f
        canvas.save()
        canvas.translate(width / 2f, height / 2f)
        canvas.scale(scale, scale)

        drawTimerRing(canvas)

        var dx = 0f
        var dy = 0f
        var squash = 0f
        when (state) {
            AgentState.WORKING -> dy = sin(t * 5f) * 2.2f
            AgentState.WAITING -> {
                val hop = max(0f, sin(t * 6f))
                dy = -hop * 8f
                squash = if (hop == 0f) 0.07f else -0.03f
            }
            AgentState.MAYBE_WAITING -> dy = sin(t * 2.2f) * 2f
            AgentState.DONE -> dy = sin(t * 1.6f) * 1.4f
            AgentState.ERROR -> dx = if ((t % 2.4f) < 0.6f) sin(t * 42f) * 3f else 0f
        }
        if (antigravity) dy = dy - 3f + sin(t * 1.9f) * 2.5f // yerçekimsiz: hep havada

        drawShadow(canvas, dy)
        canvas.translate(dx, dy)
        canvas.save()
        canvas.scale(1f + squash, 1f - squash, 0f, 30f)
        if (antigravity) drawDome(canvas, t) else drawSpark(canvas, t)
        drawFace(canvas, t)
        canvas.restore()
        drawExtras(canvas, t, dy)
        canvas.restore()

        // Bütün karakterler aynı kareye denk gelsin; yoksa ekran her biri için ayrı ayrı çizilir.
        if (animate) postInvalidateDelayed(FRAME_MS - SystemClock.uptimeMillis() % FRAME_MS)
    }

    private fun drawShadow(canvas: Canvas, lift: Float) {
        val half = 24f + lift * 0.7f
        fill.shader = null
        fill.color = 0x40000000
        box.set(-half, 36f, half, 42f)
        canvas.drawOval(box, fill)
    }

    /** Yumuşak köşeli yıldız; çalışırken gövdesi ağır ağır döner, yüzü sabit kalır. */
    private fun drawSpark(canvas: Canvas, t: Float) {
        val spin = if (state == AgentState.WORKING) t * 0.9f else 0f
        line.shader = null
        line.color = blend(color, Color.BLACK, 0.3f)
        line.strokeWidth = 6f
        val step = if (state == AgentState.DONE) 0f else sin(t * 7f) * 2f
        canvas.drawLine(-10f, 24f, -12f, 34f + step, line)
        canvas.drawLine(10f, 24f, 12f, 34f - step, line)

        path.reset()
        for (i in 0..96) {
            val a = (i / 96f * 2 * PI).toFloat()
            val r = 29f + 5.5f * cos(8 * (a - spin))
            if (i == 0) path.moveTo(r * cos(a), r * sin(a)) else path.lineTo(r * cos(a), r * sin(a))
        }
        path.close()
        fill.color = Color.BLACK // gölgenin saydamlığı gövdeye geçmesin
        fill.shader = bodyShader
        canvas.drawPath(path, fill)
        fill.shader = null
    }

    /** Kemer biçimli, altı dalgalı bir kubbe; çevresinde bir uydu dolanır. */
    private fun drawDome(canvas: Canvas, t: Float) {
        val wave = if (state == AgentState.DONE) 0f else sin(t * 4f) * 2f
        path.reset()
        path.moveTo(-30f, 24f)
        path.cubicTo(-30f, -12f, -17f, -34f, 0f, -34f)
        path.cubicTo(17f, -34f, 30f, -12f, 30f, 24f)
        path.quadTo(24f, 34f + wave, 17f, 25f)
        path.cubicTo(9f, 14f, -9f, 14f, -17f, 25f)
        path.quadTo(-24f, 34f - wave, -30f, 24f)
        path.close()
        fill.color = Color.BLACK // gölgenin saydamlığı gövdeye geçmesin
        fill.shader = bodyShader
        canvas.drawPath(path, fill)
        fill.shader = null
        fill.color = 0x55FFFFFF
        box.set(-17f, -26f, -7f, -18f)
        canvas.drawOval(box, fill)
    }

    private fun drawFace(canvas: Canvas, t: Float) {
        val eyeY = if (antigravity) -8f else -4f
        val mouthY = eyeY + 13f
        line.shader = null
        line.color = INK
        line.strokeWidth = 3f
        fill.shader = null
        val blink = (t % 3.7f) < 0.14f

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
                blink -> canvas.drawLine(x - 4f, eyeY, x + 4f, eyeY, line)
                else -> {
                    val wide = state == AgentState.WAITING
                    val rx = if (wide) 6.2f else 4.4f
                    val ry = if (wide) 7.2f else if (state == AgentState.MAYBE_WAITING) 3.6f else 5.2f
                    val look = if (state == AgentState.WORKING) sin(t * 2.3f) * 2.6f else 0f
                    fill.color = INK
                    box.set(x - rx + look, eyeY - ry, x + rx + look, eyeY + ry)
                    canvas.drawOval(box, fill)
                    fill.color = Color.WHITE
                    canvas.drawCircle(x + look + 1.6f, eyeY - ry * 0.4f, if (wide) 2.4f else 1.5f, fill)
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
                canvas.drawCircle(0f, mouthY + 1f, 3f + abs(sin(t * 3f)), fill)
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

    private fun drawExtras(canvas: Canvas, t: Float, lift: Float) {
        fill.shader = null
        when (state) {
            AgentState.WORKING -> for (i in 0..2) { // dönen kıvılcımlar / uydular
                val a = t * 2.6f + i * 2.094f
                fill.color = withAlpha(blend(color, Color.WHITE, 0.45f), 255 - i * 70)
                canvas.drawCircle(cos(a) * 42f, sin(a) * if (antigravity) 14f else 42f, 3.6f - i * 0.7f, fill)
            }
            AgentState.WAITING -> bubble(canvas, "?", 1f + 0.08f * sin(t * 8f), lift)
            AgentState.MAYBE_WAITING -> bubble(canvas, "…", 1f, lift)
            AgentState.DONE -> for ((i, p) in SPARKLES.withIndex()) {
                val s = max(0f, sin(t * 2.4f + i * 2.1f))
                sparkle(canvas, p.first, p.second, 2f + s * 4f, (s * 255).toInt())
            }
            AgentState.ERROR -> { // ter damlası
                val fall = (t % 1.6f) / 1.6f
                fill.color = withAlpha(0xFF9FD3FF.toInt(), ((1f - fall) * 255).toInt())
                val y = -24f + fall * 16f
                path.reset()
                path.moveTo(31f, y - 8f)
                path.quadTo(37f, y + 2f, 31f, y + 3f)
                path.quadTo(25f, y + 2f, 31f, y - 8f)
                canvas.drawPath(path, fill)
            }
        }
    }

    private fun bubble(canvas: Canvas, text: String, size: Float, lift: Float) {
        canvas.save()
        canvas.translate(31f, -34f - lift) // zıplarken kırpılmasın
        canvas.scale(size, size)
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

    private fun sparkle(canvas: Canvas, x: Float, y: Float, r: Float, alpha: Int) {
        fill.color = withAlpha(0xFFFFE39A.toInt(), alpha)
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
        const val FRAME_MS = 83L // saniyede 12 kare: el çizimi animasyon hızı, pil dostu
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
