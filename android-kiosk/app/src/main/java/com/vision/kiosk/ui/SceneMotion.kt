package com.vision.kiosk.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import com.vision.kiosk.model.VisionTheme
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * Zengin stillerin hareketli katmanı, 1006x601 tasarım ölçüsünde çizilir.
 * Durağan zemin [MirrorScene]'de bir kez çizilir; burada yalnız kıpırdayanlar vardır.
 */
class SceneMotion(private val theme: VisionTheme) {

    private class Particle(val x: Float, val phase: Float, val size: Float, val alpha: Int, val period: Float)

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val rect = RectF()

    private val particles: List<Particle> = Random(16).let { random ->
        when (theme) {
            VisionTheme.RAIN -> List(90) {
                Particle(
                    random.nextInt(8, 1000).toFloat(), random.nextFloat(),
                    random.nextInt(14, 38).toFloat(), random.nextInt(26, 90), 2.2f + random.nextFloat() * 1.4f
                )
            }
            VisionTheme.SNOW -> List(130) {
                Particle(
                    random.nextInt(8, 1000).toFloat(), random.nextFloat(),
                    listOf(1.4f, 1.8f, 2.4f, 3.4f).random(random), 240, 9f + random.nextFloat() * 8f
                )
            }
            else -> emptyList()
        }
    }

    // Kutup ışığı: yumuşak bir sütun bir kez üretilir, sonra yalnız yeri ve saydamlığı değişir.
    private val green by lazy { column(Color.rgb(0x47, 0xF0, 0xB0)) }
    private val violet by lazy { column(Color.rgb(0x8B, 0x6C, 0xFF)) }
    private val auroraBuffer by lazy {
        Bitmap.createBitmap(
            SceneMotionMath.AURORA_BUFFER_WIDTH,
            SceneMotionMath.AURORA_BUFFER_HEIGHT,
            Bitmap.Config.ARGB_8888
        )
    }
    private val auroraCanvas by lazy {
        Canvas(auroraBuffer).apply {
            scale(
                SceneMotionMath.AURORA_BUFFER_WIDTH / SceneMotionMath.DESIGN_WIDTH,
                SceneMotionMath.AURORA_BUFFER_HEIGHT / SceneMotionMath.DESIGN_HEIGHT
            )
        }
    }
    private val auroraDestRect = RectF(0f, 0f, SceneMotionMath.DESIGN_WIDTH, SceneMotionMath.DESIGN_HEIGHT)
    private val mountains by lazy {
        Path().apply {
            moveTo(0f, 470f)
            for ((x, y) in listOf(
                210 to 392, 292 to 440, 430 to 350, 560 to 448,
                660 to 400, 780 to 462, 900 to 372, 1006 to 440, 1006 to 601, 0 to 601
            )) lineTo(x.toFloat(), y.toFloat())
            close()
        }
    }

    fun draw(canvas: Canvas, seconds: Float) {
        when (theme) {
            VisionTheme.ORBIT -> orbit(canvas, seconds)
            VisionTheme.AURORA -> aurora(canvas, seconds)
            VisionTheme.RAIN -> rain(canvas, seconds)
            VisionTheme.SNOW -> snow(canvas, seconds)
            else -> Unit
        }
    }

    private fun orbit(canvas: Canvas, seconds: Float) {
        fun planet(rx: Float, ry: Float, color: Int, r: Float, period: Float, phase: Float) {
            val angle = TAU * (seconds / period + phase)
            paint.color = color
            for (j in 14 downTo 0) {
                val a = angle - j * 0.035f
                paint.alpha = if (j == 0) 255 else (76 * (1 - j / 15f)).toInt()
                canvas.drawCircle(503f + rx * cos(a), 262f + ry * sin(a), r * (1 - j / 18f), paint)
            }
        }
        planet(250f, 92f, Color.rgb(0xC9, 0xB0, 0x8A), 7f, 40f, 0.1f)
        planet(330f, 135f, Color.rgb(0x6F, 0xA8, 0xDC), 13f, 75f, 0.55f)
        planet(408f, 180f, Color.rgb(0xD9, 0x70, 0x4A), 10f, 120f, 0.82f)
    }

    private fun column(color: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(16, 64, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val clear = color and 0x00FFFFFF
        val p = Paint()
        // Yatayda ortadan kenara, dikeyde yukarıdan aşağı yumuşar.
        for (x in 0 until 16) {
            val strength = sin(PI.toFloat() * (x + 0.5f) / 16f)
            val peak = clear or ((150 * strength * strength).toInt() shl 24)
            p.shader = LinearGradient(0f, 0f, 0f, 64f, intArrayOf(clear, peak, clear), floatArrayOf(0f, 0.62f, 1f), Shader.TileMode.CLAMP)
            canvas.drawRect(x.toFloat(), 0f, x + 1f, 64f, p)
        }
        return bitmap
    }

    private fun aurora(canvas: Canvas, seconds: Float) {
        val t = seconds / 24f
        val samples = SceneMotionMath.auroraSamples
        val xs = samples.xs
        val xDiv150 = samples.xDiv150
        val xDiv57 = samples.xDiv57
        val xDiv41 = samples.xDiv41
        val count = samples.count
        val buffer = auroraBuffer
        val bufferCanvas = auroraCanvas
        buffer.eraseColor(Color.TRANSPARENT)

        fun band(n: Int, image: Bitmap, base: Float, amp: Float, phase: Float, height: Float) {
            val wave = TAU * (t + phase)
            val pulse = n * 2f + TAU * t * 2f
            val halfHeight = height * 0.5f
            for (i in 0 until count) {
                val x = xs[i]
                val y = base + amp * sin(xDiv150[i] + wave) + 16f * sin(xDiv57[i] - wave)
                val strength = 0.35f + 0.65f * (0.5f + 0.5f * sin(xDiv41[i] + pulse))
                paint.alpha = (200 * strength).toInt()
                rect.set(x, y - halfHeight, x + SceneMotionMath.AURORA_COLUMN_WIDTH, y + halfHeight)
                bufferCanvas.drawBitmap(image, null, rect, paint)
            }
        }

        paint.color = Color.BLACK
        band(0, violet, 120f, 34f, 0f, 200f)
        band(1, green, 170f, 48f, 0.35f, 220f)
        band(2, green, 130f, 30f, 0.7f, 160f)
        paint.alpha = 255
        canvas.drawBitmap(buffer, null, auroraDestRect, paint)
        paint.color = Color.rgb(0x05, 0x0B, 0x14)
        canvas.drawPath(mountains, paint)
    }

    private fun rain(canvas: Canvas, seconds: Float) {
        paint.color = Color.rgb(0xCF, 0xE4, 0xF5)
        paint.strokeWidth = 1.3f
        for (drop in particles) {
            val y = ((drop.phase + seconds / drop.period) % 1f) * 680f - 60f
            paint.alpha = drop.alpha
            canvas.drawLine(drop.x, y, drop.x - 4f, y + drop.size, paint)
        }
        // Camdan süzülen iki iri damla.
        val windowDrops = SceneMotionMath.WINDOW_DROPS
        for (i in windowDrops.indices) {
            val drop = windowDrops[i]
            val x = drop.x
            val y = 80f + ((drop.phase + seconds / 11f) % 1f) * 340f
            paint.color = Color.rgb(0xDD, 0xEB, 0xF5)
            paint.alpha = 46
            paint.strokeWidth = 2f
            canvas.drawLine(x, y - drop.length * 0.6f, x, y, paint)
            paint.alpha = 115
            canvas.drawCircle(x, y, 6f, paint)
            paint.color = Color.WHITE
            paint.alpha = 230
            canvas.drawCircle(x - 2f, y - 2f, 2f, paint)
        }
    }

    private fun snow(canvas: Canvas, seconds: Float) {
        paint.color = Color.WHITE
        for (flake in particles) {
            val y = ((flake.phase + seconds / flake.period) % 1f) * 520f - 10f
            val x = flake.x + 14f * sin(TAU * (seconds / 7f + flake.phase * 5))
            paint.alpha = flake.alpha
            canvas.drawCircle(x, y, flake.size, paint)
        }
    }

    companion object {
        private const val TAU = (2 * PI).toFloat()

        fun moves(theme: VisionTheme) = theme == VisionTheme.ORBIT || theme == VisionTheme.AURORA ||
            theme == VisionTheme.RAIN || theme == VisionTheme.SNOW
    }
}
