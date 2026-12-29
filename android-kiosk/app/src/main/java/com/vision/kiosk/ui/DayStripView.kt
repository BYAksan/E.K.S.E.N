package com.vision.kiosk.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator
import com.vision.kiosk.R
import com.vision.kiosk.util.Daylight
import com.vision.kiosk.util.NightModeHelper

/**
 * Gün şeridi: saat, gün ışığı, saatlik yağış olasılığı ve ajanda tek eksende.
 * Yalnızca veri değişince yeniden çizilir; boştayken animasyon yoktur.
 */
class DayStripView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    private val d = resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val band = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)

    private var now = 0
    private var sunrise = -1
    private var sunset = -1
    private var rain: List<Int> = emptyList()
    private var tasks: List<DayStripMath.Task> = emptyList()
    private var night = false
    /** Temanın yazı tipi (değişken ağırlıklı); yoksa sistem yazısı. */
    private val themeFont: Typeface? = ThemeRes.resId(context, R.attr.visionCanvasFont)
        .takeIf { it != 0 }
        ?.let { resources.getFont(it) }
    private val labelAll: Boolean =
        context.obtainStyledAttributes(attrs, R.styleable.DayStripView).run {
            getBoolean(R.styleable.DayStripView_labelAllTasks, false).also { recycle() }
        }
    private var next: DayStripMath.Task? = null
    private var sorted: List<DayStripMath.Task> = emptyList()
    private var times: List<String> = emptyList()
    private var shortTitles: List<String> = emptyList()
    private var nextTitle = ""
    private var nextWhen = ""
    private var reveal = 1f
    private var animator: ValueAnimator? = null

    private var primary = 0
    private var muted = 0
    private var accent = 0
    private var background0 = 0
    private var dim = 0
    private var bright = 0

    init {
        resolveColors()
    }

    fun setData(
        nowMinutes: Int,
        sunriseMinutes: Int,
        sunsetMinutes: Int,
        rainByHour: List<Int>,
        items: List<DayStripMath.Task>
    ) {
        if (now == nowMinutes && sunrise == sunriseMinutes && sunset == sunsetMinutes &&
            rain == rainByHour && tasks == items
        ) return
        val daylightChanged = sunrise != sunriseMinutes || sunset != sunsetMinutes
        now = nowMinutes
        sunrise = sunriseMinutes
        sunset = sunsetMinutes
        rain = rainByHour
        tasks = items
        sorted = items.sortedBy { it.minutes }
        times = sorted.map { NightModeHelper.formatMinutes(it.minutes) }
        shortTitles = sorted.map { it.title.take(13).trimEnd() + "…" }
        next = DayStripMath.next(items, nowMinutes)
        nextTitle = next?.let { "${NightModeHelper.formatMinutes(it.minutes)} ${it.title}" } ?: ""
        nextWhen = next?.let { DayStripMath.remaining(it.minutes - nowMinutes) } ?: ""
        contentDescription = if (nextTitle.isEmpty()) "Gün şeridi" else "Sıradaki iş $nextTitle, $nextWhen"
        if (daylightChanged) buildBand()
        invalidate()
    }

    /** Sahneli temalarda şerit zemine göre kendi renklerini kullanır (gece hariç). */
    var scenePalette: MirrorScene.Strip? = null
        set(value) {
            field = value
            resolveColors()
            buildBand()
            invalidate()
        }

    /** Sıradaki işi stilin kendisi yazıyorsa şerit tekrar etmez. */
    var showNext = true
        set(value) {
            field = value
            invalidate()
        }

    fun setNight(value: Boolean) {
        if (night == value) return
        night = value
        resolveColors()
        buildBand()
        invalidate()
    }

    /** Ekrana girişte şeridi soldan çizer; sistem animasyonları kapalıysa atlanır. */
    fun playReveal() {
        animator?.cancel()
        if (!ValueAnimator.areAnimatorsEnabled()) {
            reveal = 1f
            invalidate()
            return
        }
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 800L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                reveal = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        reveal = 1f
        super.onDetachedFromWindow()
    }

    private fun resolveColors() {
        if (night) {
            primary = context.getColor(R.color.night_amber_primary)
            accent = primary
            muted = context.getColor(R.color.night_amber_muted)
            background0 = context.getColor(R.color.night_root_black)
            dim = 0xFF241004.toInt()
            bright = muted
        } else {
            primary = ThemeRes.color(context, R.attr.visionTextPrimary)
            accent = ThemeRes.color(context, R.attr.visionAccent)
            muted = ThemeRes.color(context, R.attr.visionTextMuted)
            background0 = ThemeRes.color(context, R.attr.visionBackground)
            dim = ThemeRes.color(context, R.attr.visionDividerColor)
            bright = muted
            scenePalette?.let {
                primary = it.ink
                accent = it.ink
                muted = it.muted
                dim = it.track
                bright = it.day
            }
        }
    }

    private fun buildBand() {
        if (width == 0) return
        val rise = DayStripMath.fraction(if (sunrise >= 0) sunrise else Daylight.DEFAULT_SUNRISE)
        val set = DayStripMath.fraction(if (sunset >= 0) sunset else Daylight.DEFAULT_SUNSET)
        val a = (rise + 0.08f).coerceIn(0.02f, 0.45f)
        val b = (set - 0.08f).coerceIn(0.55f, 0.95f)
        band.shader = LinearGradient(
            0f, 0f, width.toFloat(), 0f,
            intArrayOf(dim, bright, bright, dim),
            floatArrayOf((rise - 0.04f).coerceAtLeast(0f), a, b, (set + 0.04f).coerceAtMost(1f)),
            Shader.TileMode.CLAMP
        )
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = buildBand()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), (HEIGHT_DP * d).toInt())
    }

    private fun useFont(bold: Boolean) {
        val font = themeFont
        if (font == null) {
            text.typeface = if (bold) medium else Typeface.DEFAULT
        } else {
            text.typeface = font
            text.fontVariationSettings = if (bold) "'wght' 500" else "'wght' 400"
        }
    }

    private fun x(minutes: Int): Float = DayStripMath.fraction(minutes) * width

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val bandTop = BAND_TOP_DP * d
        val center = bandTop + 5 * d
        canvas.save()
        if (reveal < 1f) canvas.clipRect(0f, 0f, w * reveal, height.toFloat())

        // Yağış olasılığı (%20 ve üzeri)
        val hourWidth = w / 18f
        fill.color = muted
        fill.alpha = if (night) 90 else 70
        for (hour in 6 until minOf(rain.size, 24)) {
            val p = rain[hour]
            if (p < 20) continue
            val left = x(hour * 60) + 2 * d
            rect.set(left, bandTop - 6 * d - p * 0.24f * d, left + hourWidth - 4 * d, bandTop - 6 * d)
            canvas.drawRoundRect(rect, 3 * d, 3 * d, fill)
        }
        fill.alpha = 255

        rect.set(0f, bandTop, w, bandTop + 10 * d)
        canvas.drawRoundRect(rect, 5 * d, 5 * d, band)

        // Saat çentikleri ve etiketleri
        useFont(bold = false)
        text.textSize = 13 * d
        text.color = muted
        fill.color = muted
        for (hour in 6..24) {
            val major = hour % 6 == 0
            val px = x(hour * 60).coerceIn(d, w - d)
            canvas.drawRect(px - d, bandTop + 16 * d, px + d, bandTop + (if (major) 27 else 22) * d, fill)
        }
        text.textAlign = Paint.Align.LEFT
        canvas.drawText("06", 0f, bandTop + 44 * d, text)
        text.textAlign = Paint.Align.CENTER
        canvas.drawText("12", x(12 * 60), bandTop + 44 * d, text)
        canvas.drawText("18", x(18 * 60), bandTop + 44 * d, text)
        text.textAlign = Paint.Align.RIGHT
        canvas.drawText("00", w, bandTop + 44 * d, text)

        // İşler
        for (i in tasks.indices) {
            val task = tasks[i]
            if (task.minutes < DayStripMath.START_MINUTES) continue
            val px = x(task.minutes)
            val passed = task.done || task.minutes <= now
            val radius = if (task == next) 8 * d else 6 * d
            fill.color = if (passed) muted else background0
            canvas.drawCircle(px, center, radius + 2 * d, fill)
            fill.color = if (passed) background0 else primary
            canvas.drawCircle(px, center, radius, fill)
        }

        // Şu an
        if (now >= DayStripMath.START_MINUTES) {
            val px = x(now).coerceIn(2 * d, w - 2 * d)
            fill.color = accent
            rect.set(px - 1.5f * d, bandTop - 22 * d, px + 1.5f * d, bandTop + 30 * d)
            canvas.drawRoundRect(rect, 1.5f * d, 1.5f * d, fill)
        }

        // Bilgi ekranı: her işin saati ve adı; üst üste binecekse ad atlanır
        if (labelAll) {
            drawAllLabels(canvas, w)
            canvas.restore()
            return
        }

        // Sıradaki iş
        next?.takeIf { showNext }?.let {
            text.textAlign = Paint.Align.LEFT
            useFont(bold = true)
            text.textSize = 18 * d
            val labelWidth = text.measureText(nextTitle)
            val left = (x(it.minutes) - 6 * d).coerceIn(0f, maxOf(0f, w - labelWidth))
            text.color = primary
            canvas.drawText(nextTitle, left, 20 * d, text)
            useFont(bold = false)
            text.textSize = 14 * d
            text.color = accent
            canvas.drawText(nextWhen, left, 40 * d, text)
        }
        canvas.restore()
    }

    private fun drawAllLabels(canvas: Canvas, w: Float) {
        text.textAlign = Paint.Align.LEFT
        var free = 0f
        for (i in sorted.indices) {
            val task = sorted[i]
            if (task.minutes < DayStripMath.START_MINUTES) continue
            text.textSize = 14 * d
            useFont(bold = true)
            val title = if (task.title.length > 14) shortTitles[i] else task.title
            val labelWidth = text.measureText(title)
            val left = (x(task.minutes) - 6 * d).coerceIn(0f, maxOf(0f, w - labelWidth))
            if (left < free) continue
            text.color = if (task.done || task.minutes <= now) muted else if (task == next) accent else primary
            canvas.drawText(title, left, 36 * d, text)
            useFont(bold = false)
            text.textSize = 12 * d
            text.color = muted
            canvas.drawText(times[i], left, 18 * d, text)
            free = left + labelWidth + 10 * d
        }
    }

    private companion object {
        const val BAND_TOP_DP = 78f
        const val HEIGHT_DP = 126f
    }
}
