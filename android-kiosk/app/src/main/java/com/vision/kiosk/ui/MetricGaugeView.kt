package com.vision.kiosk.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import androidx.core.view.ViewCompat
import com.vision.kiosk.R
import kotlin.math.roundToInt

/**
 * Yatay çentik cetveli (metric gauge) — harici kütüphane yok, saf [View] + [Canvas].
 *
 * `onDraw` içinde sıfır bellek tahsisi: tüm [Paint] alanları önceden oluşturulur.
 * Dikey çentikler dolulukla boyanır; `dangerAt` eşiğinde tek bir işaret çizilir.
 * Dolgu rengi [MetricGaugeMath.level] ile NORMAL/WARNING/CRITICAL'e göre değişir.
 */
class MetricGaugeView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density: Float = resources.displayMetrics.density

    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = BAR_DP * density
        strokeCap = Paint.Cap.ROUND
    }
    private val markPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * density
    }

    private var trackColor: Int = ThemeRes.color(context, R.attr.visionTrackOffColor)
    private var fillColor: Int = ThemeRes.color(context, R.attr.visionAccent)
    private var warnColor: Int = ThemeRes.color(context, R.attr.visionWarning)
    private var dangerColor: Int = ThemeRes.color(context, R.attr.visionDanger)
    private var tickColor: Int = ThemeRes.color(context, R.attr.visionTextMuted)

    private var fraction: Float = 0f
    /** Negatif değer = çentik çizilmez (devre dışı). */
    private var warnAt: Float = -1f
    private var dangerAt: Float = -1f

    init {
        if (importantForAccessibility == IMPORTANT_FOR_ACCESSIBILITY_AUTO) {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        }
        updateAccessibilityState()
    }

    fun setFraction(f: Float) {
        fraction = if (f.isNaN()) 0f else f.coerceIn(0f, 1f)
        updateAccessibilityState()
        invalidate()
    }

    /** Eşik çentikleri; `0..1` dışı (negatif) değerler o çentiği devre dışı bırakır. */
    fun setThresholds(warnAt: Float, dangerAt: Float) {
        this.warnAt = warnAt
        this.dangerAt = dangerAt
        updateAccessibilityState()
        invalidate()
    }

    private fun updateAccessibilityState() {
        ViewCompat.setStateDescription(
            this,
            formatStateDescription(
                fraction = fraction,
                warnAt = warnAt,
                dangerAt = dangerAt,
                normalLabel = context.getString(R.string.a11y_level_normal),
                warningLabel = context.getString(R.string.a11y_level_warning),
                criticalLabel = context.getString(R.string.a11y_level_critical)
            )
        )
    }

    fun setColors(track: Int, fill: Int, warnColor: Int, dangerColor: Int, tickColor: Int) {
        this.trackColor = track
        this.fillColor = fill
        this.warnColor = warnColor
        this.dangerColor = dangerColor
        this.tickColor = tickColor
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val step = STEP_DP * density
        val count = (w / step).toInt()
        if (count < 2) return

        val effWarn = if (warnAt >= 0f) warnAt else DISABLED_THRESHOLD
        val effDanger = if (dangerAt >= 0f) dangerAt else DISABLED_THRESHOLD
        val filledColor = when (MetricGaugeMath.level(fraction, effWarn, effDanger)) {
            MetricGaugeMath.GaugeLevel.NORMAL -> fillColor
            MetricGaugeMath.GaugeLevel.WARNING -> warnColor
            MetricGaugeMath.GaugeLevel.CRITICAL -> dangerColor
        }
        val filled = Math.round(count * fraction)
        val inset = 4f * density
        for (i in 0 until count) {
            val x = i * step + BAR_DP * density
            barPaint.color = if (i < filled) filledColor else trackColor
            canvas.drawLine(x, inset, x, h - inset, barPaint)
        }

        // Kritik eşik işareti
        if (dangerAt >= 0f) {
            markPaint.color = tickColor
            val x = count * step * dangerAt.coerceIn(0f, 1f)
            canvas.drawLine(x, 0f, x, h, markPaint)
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) {
            (200 * density).toInt()
        } else {
            MeasureSpec.getSize(widthMeasureSpec)
        }
        setMeasuredDimension(w, resolveSize((24 * density).toInt(), heightMeasureSpec))
    }

    companion object {
        private const val BAR_DP = 3.5f
        private const val STEP_DP = 7.5f

        /** Devre dışı eşik işareti: `0..1` aralığındaki kesri asla aşmaz. */
        private const val DISABLED_THRESHOLD = 2f

        fun formatStateDescription(
            fraction: Float,
            warnAt: Float,
            dangerAt: Float,
            normalLabel: String,
            warningLabel: String,
            criticalLabel: String
        ): String {
            val safe = if (fraction.isNaN()) 0f else fraction.coerceIn(0f, 1f)
            val pct = (safe * 100f).roundToInt()
            val effWarn = if (warnAt >= 0f) warnAt else DISABLED_THRESHOLD
            val effDanger = if (dangerAt >= 0f) dangerAt else DISABLED_THRESHOLD
            val levelLabel = when (MetricGaugeMath.level(safe, effWarn, effDanger)) {
                MetricGaugeMath.GaugeLevel.NORMAL -> normalLabel
                MetricGaugeMath.GaugeLevel.WARNING -> warningLabel
                MetricGaugeMath.GaugeLevel.CRITICAL -> criticalLabel
            }
            return "%$pct, $levelLabel"
        }
    }
}
