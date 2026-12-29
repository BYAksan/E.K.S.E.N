package com.vision.kiosk.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import androidx.core.content.res.ResourcesCompat
import com.vision.kiosk.R
import com.vision.kiosk.model.VisionTheme
import com.vision.kiosk.util.Daylight
import com.vision.kiosk.util.NightModeHelper
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.cos
import kotlin.math.sin

/**
 * Saati kendi biçiminde gösteren stillerin çizimi (1006x601 tasarım ölçüsü).
 * Hazır saat yazısı yerine geçer; hareket yoktur.
 */
class FaceArt(context: Context, private val theme: VisionTheme) {

    data class Data(
        val minutes: Int,
        val date: Date,
        val city: String,
        val temperature: String,
        val sunrise: Int,
        val sunset: Int,
        val tasks: List<DayStripMath.Task>
    )

    private val tr = Locale("tr", "TR")
    private val jost = ResourcesCompat.getFont(context, R.font.jost)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = jost }
    private val rect = RectF()
    private val flap = LinearGradient(
        0f, 130f, 0f, 366f, Color.parseColor("#2E2D2A"), Color.parseColor("#1B1A18"), Shader.TileMode.CLAMP
    )

    /** Görünen genişlik (tasarım biriminde); ray gizliyken 1006, açıkken daha dar. */
    private var width = 1006f

    /** Çizim 547 eksenine göre yazıldı; görünen alanın ortasına kaydırılır. */
    fun draw(canvas: Canvas, data: Data, visibleWidth: Float = 1006f) {
        width = visibleWidth
        canvas.save()
        canvas.translate(width / 2f - 547f, 0f)
        when (theme) {
            VisionTheme.DIAL -> dial(canvas, data)
            VisionTheme.BOARD -> board(canvas, data)
            VisionTheme.WORDS -> words(canvas, data)
            else -> Unit
        }
        canvas.restore()
    }

    private fun write(
        canvas: Canvas, value: String, x: Float, y: Float, size: Float, color: String,
        weight: Int = 400, align: Paint.Align = Paint.Align.CENTER
    ) {
        text.textSize = size
        text.color = Color.parseColor(color)
        text.textAlign = align
        text.fontVariationSettings = "'wght' $weight"
        canvas.drawText(value, x, y, text)
    }

    private fun clock(data: Data) = "%02d:%02d".format(data.minutes / 60, data.minutes % 60)

    private fun nextLine(data: Data): String? = DayStripMath.next(data.tasks, data.minutes)?.let {
        "${NightModeHelper.formatMinutes(it.minutes)} ${it.title.take(28)} · ${DayStripMath.remaining(it.minutes - data.minutes)}"
    }

    // --- Kadran: 24 saat bir halkada, gece yarısı altta.

    private fun angle(minutes: Int) = minutes / 1440f * 360f + 90f

    private fun polar(radius: Float, degrees: Float): Pair<Float, Float> {
        val a = Math.toRadians(degrees.toDouble())
        return 547f + radius * cos(a).toFloat() to 300f + radius * sin(a).toFloat()
    }

    private fun dial(canvas: Canvas, data: Data) {
        rect.set(547f - 215f, 300f - 215f, 547f + 215f, 300f + 215f)
        line.strokeCap = Paint.Cap.ROUND
        line.strokeWidth = 14f
        line.color = Color.parseColor("#23211D")
        canvas.drawOval(rect, line)
        val rise = if (data.sunrise >= 0) data.sunrise else Daylight.DEFAULT_SUNRISE
        val set = if (data.sunset >= 0) data.sunset else Daylight.DEFAULT_SUNSET
        line.color = Color.parseColor("#C9B37E")
        canvas.drawArc(rect, angle(rise), angle(set) - angle(rise), false, line)

        line.color = Color.parseColor("#8C877C")
        line.strokeCap = Paint.Cap.BUTT
        for (hour in 0 until 24) {
            val major = hour % 6 == 0
            line.strokeWidth = if (major) 2f else 1f
            val (x0, y0) = polar(238f, angle(hour * 60))
            val (x1, y1) = polar(if (major) 226f else 232f, angle(hour * 60))
            canvas.drawLine(x0, y0, x1, y1, line)
            if (major) {
                val (x, y) = polar(258f, angle(hour * 60))
                write(canvas, "%02d".format(hour), x, y + 5f, 14f, "#8C877C")
            }
        }
        // İşler halkanın üstünde küçük boncuklar.
        for (task in data.tasks) {
            val (x, y) = polar(215f, angle(task.minutes))
            fill.color = Color.parseColor("#050505")
            canvas.drawCircle(x, y, 6f, fill)
            fill.color = Color.parseColor(if (task.done || task.minutes <= data.minutes) "#8C877C" else "#F3EDE0")
            canvas.drawCircle(x, y, 3.5f, fill)
        }
        val (nx, ny) = polar(215f, angle(data.minutes))
        fill.color = Color.parseColor("#2EF3EDE0")
        canvas.drawCircle(nx, ny, 26f, fill)
        fill.color = Color.parseColor("#F3EDE0")
        canvas.drawCircle(nx, ny, 13f, fill)

        write(canvas, "${data.city} · ${data.temperature}".trimEnd(' ', '·'), 547f, 220f, 20f, "#C9B37E")
        write(canvas, clock(data), 547f, 335f, 126f, "#F3EDE0", 300)
        write(canvas, SimpleDateFormat("d MMMM, EEEE", tr).format(data.date), 547f, 384f, 20f, "#978F80")
        DayStripMath.next(data.tasks, data.minutes)?.let {
            write(canvas, "${NightModeHelper.formatMinutes(it.minutes)} ${it.title.take(18)}", 547f, 418f, 16f, "#C9B37E")
        }
    }

    // --- Pano: katlanan haneli tabela.

    private fun board(canvas: Canvas, data: Data) {
        val value = "%02d%02d".format(data.minutes / 60, data.minutes % 60)
        floatArrayOf(196f, 358f, 586f, 748f).forEachIndexed { i, x -> digit(canvas, x, value[i].toString()) }
        fill.color = Color.parseColor("#F2B63C")
        canvas.drawCircle(547f, 215f, 11f, fill)
        canvas.drawCircle(547f, 281f, 11f, fill)

        val day = SimpleDateFormat("EEEE d", tr).format(data.date).uppercase(tr)
        tiles(canvas, 547f - width / 2f + 48f, 38f, day)
        val place = "${data.city.take(12)} ${data.temperature}".trim().uppercase(tr)
        tiles(canvas, 547f + width / 2f - 48f - place.length * 27f + 3f, 38f, place)
        DayStripMath.next(data.tasks, data.minutes)?.let {
            val time = NightModeHelper.formatMinutes(it.minutes).replace(':', '.')
            tiles(canvas, 196f, 400f, "$time ${it.title.uppercase(tr)}".take(19).trimEnd())
            write(
                canvas, DayStripMath.remaining(it.minutes - data.minutes), 898f, 426f, 17f,
                "#8F8B80", align = Paint.Align.RIGHT
            )
        }
    }

    private fun digit(canvas: Canvas, x: Float, value: String) {
        rect.set(x, 130f, x + 150f, 366f)
        fill.color = Color.WHITE
        fill.shader = flap
        canvas.drawRoundRect(rect, 12f, 12f, fill)
        fill.shader = null
        write(canvas, value, x + 75f, 314f, 190f, "#F4F1E8", 500)
        rect.set(x, 130f, x + 150f, 248f)
        fill.color = Color.parseColor("#09FFFFFF")
        canvas.drawRoundRect(rect, 12f, 12f, fill)
        fill.color = Color.parseColor("#0A0A0A")
        canvas.drawRect(x, 246f, x + 150f, 250f, fill)
        fill.color = Color.parseColor("#565552")
        for (px in floatArrayOf(x - 4f, x + 146f)) {
            rect.set(px, 235f, px + 8f, 261f)
            canvas.drawRoundRect(rect, 3f, 3f, fill)
        }
    }

    private fun tiles(canvas: Canvas, x: Float, y: Float, value: String) {
        value.forEachIndexed { i, ch ->
            if (ch == ' ') return@forEachIndexed
            val left = x + i * 27f
            rect.set(left, y, left + 24f, y + 36f)
            fill.color = Color.parseColor("#232220")
            canvas.drawRoundRect(rect, 3f, 3f, fill)
            write(canvas, ch.toString(), left + 12f, y + 26f, 22f, "#F2B63C", 500)
            fill.color = Color.parseColor("#0A0A0A")
            canvas.drawRect(left, y + 17f, left + 24f, y + 18.5f, fill)
        }
    }

    // --- Kelime Saati: saati harf tablosunda yazıyla söyler.

    private fun words(canvas: Canvas, data: Data) {
        val words = WordClock.words(data.minutes / 60, data.minutes % 60)
        WordClock.grid(words).forEachIndexed { row, letters ->
            letters.forEachIndexed { column, ch ->
                val lit = words.any { it.row == row && column >= it.column && column < it.column + it.text.length }
                write(
                    canvas, ch.toString(), 207f + column * 68f, 140f + row * 62f, 40f,
                    if (lit) "#F6EFE0" else "#35322C", if (lit) 500 else 300
                )
            }
        }
        val date = SimpleDateFormat("d MMMM EEEE", tr).format(data.date)
        val caption = listOf(clock(data), date, "${data.city} ${data.temperature}".trim()).joinToString(" · ")
        write(canvas, caption, 547f, 520f, 22f, "#A79F90")
        nextLine(data)?.let { write(canvas, it, 547f, 556f, 17f, "#E8C98A") }
    }

    companion object {
        fun draws(theme: VisionTheme) =
            theme == VisionTheme.DIAL || theme == VisionTheme.BOARD || theme == VisionTheme.WORDS

        /** Ayarlar'daki küçük önizleme için örnek değerler. */
        val SAMPLE = Data(5 * 60 + 8, Date(), "Ankara", "10°", -1, -1, emptyList())
    }
}
