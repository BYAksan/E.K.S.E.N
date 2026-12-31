package com.vision.kiosk.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import androidx.core.graphics.ColorUtils
import com.vision.kiosk.R
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Özel Canvas sparkline grafiği — harici kütüphane yok, saf [View] + [Canvas].
 *
 * `onDraw` içinde sıfır bellek ayırması: tüm [Paint] ve [Path] alanları
 * önceden oluşturulur; [LinearGradient] yalnızca boyut veya dolgu rengi
 * değişince yeniden hesaplanır. Min/maks eksen etiketleri [setValues]
 * sırasında önceden biçimlendirilir, `onDraw` yalnızca hazır dizgileri çizer.
 *
 * 0 veya 1 veri noktasında da çökmeden temiz ince grid / yatay çizgi /
 * tek nokta çizer. Yumuşak çizgi (2.5dp), altında yarı saydam gradient
 * dolgu (tepe noktası alpha 56), son noktada vurgulu daire, %25/%50/%75
 * yatay kılavuz çizgileri ve sol üst/sol alt köşede min/maks eksen okuması.
 */
class SparklineView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density: Float = resources.displayMetrics.density

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
    }
    /** Min/maks eksen etiketleri için önceden hazırlanmış boya (yalnızca yardımcı okuma). */
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 12f * density
    }

    private val linePath = Path()
    private val fillPath = Path()
    private val gridLines = floatArrayOf(0.25f, 0.5f, 0.75f)

    @Volatile
    private var values: List<Float> = emptyList()

    // Eksen etiketleri `setValues`'te önceden hesaplanır; `onDraw` tahsis yapmaz.
    private var minValue = 0f
    private var maxValue = 100f
    private var minLabel = "0"
    private var maxLabel = "100"

    private var gradient: LinearGradient? = null
    private var gradientHeight = -1
    private var decimalPrecision: Int? = null

    init {
        if (importantForAccessibility == IMPORTANT_FOR_ACCESSIBILITY_AUTO) {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        }
        updateAccessibilityDescription()
    }

    /**
     * Optional fixed decimal precision for axis labels (e.g. `2` for market prices).
     * When `null`, preserves default CPU% formatting.
     */
    fun setDecimalPrecision(decimals: Int? = null) {
        decimalPrecision = decimals?.coerceIn(0, 6)
        minLabel = formatAxisLabel(minValue, decimalPrecision)
        maxLabel = formatAxisLabel(maxValue, decimalPrecision)
        updateAccessibilityDescription()
        invalidate()
    }

    /** En fazla son 30 ölçüm çizilir; min/maks etiketleri de burada hazırlanır. */
    fun setValues(newValues: List<Float>) {
        values = SparklineScaler.clampToMax(newValues)
        val range = SparklineScaler.range(values)
        minValue = range.start
        maxValue = range.endInclusive
        minLabel = formatAxisLabel(minValue, decimalPrecision)
        maxLabel = formatAxisLabel(maxValue, decimalPrecision)
        updateAccessibilityDescription()
        invalidate()
    }

    private fun updateAccessibilityDescription() {
        contentDescription = formatAccessibilityDescription(
            values = values,
            decimalPrecision = decimalPrecision,
            emptyLabel = context.getString(R.string.a11y_sparkline_empty),
            summaryFormat = { last, min, max ->
                context.getString(R.string.a11y_sparkline_summary_fmt, last, min, max)
            }
        )
    }

    /** Eksen etiketlerinin (muted) rengi. */
    fun setAxisTextColor(color: Int) {
        textPaint.color = color
        invalidate()
    }

    fun setLineColor(color: Int) {
        linePaint.color = color
        dotPaint.color = color
        ringPaint.color = color
        invalidate()
    }

    fun setFillColor(color: Int) {
        fillPaint.color = color
        gradient = null // bir sonraki çizimde (veya boyut değişince) yeniden kurulur
        if (height > 0) rebuildGradient(height)
        invalidate()
    }

    fun setGridColor(color: Int) {
        gridPaint.color = color
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (h != gradientHeight) {
            gradientHeight = h
            rebuildGradient(h)
        }
    }

    /** LinearGradient yalnızca boyut değişince (veya renk değişince) güncellenir. */
    private fun rebuildGradient(h: Int) {
        if (h <= 0) return
        val base = fillPaint.color
        // Tepe (üst) renk yarı saydam: tam opak dolgu yerine alpha 56.
        gradient = LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            ColorUtils.setAlphaComponent(base, 56), ColorUtils.setAlphaComponent(base, 0),
            Shader.TileMode.CLAMP
        )
        fillPaint.shader = gradient
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        // 2-3 yatay kılavuz çizgisi (25% / 50% / 75%)
        for (f in gridLines) {
            val y = h * f
            canvas.drawLine(0f, y, w, y, gridPaint)
        }

        val n = values.size
        if (n == 0) return // yalnızca grid çizildi

        if (gradient == null) rebuildGradient(height)

        val pad = linePaint.strokeWidth / 2f + 2f * density
        // min/max `setValues`'te önceden hesaplanmış alanlardan okunur (tahsis yok).
        val min = minValue
        val max = maxValue

        // Sol üst köşe: maks, sol alt köşe: min eksen değeri.
        canvas.drawText(maxLabel, pad, pad + textPaint.textSize, textPaint)
        canvas.drawText(minLabel, pad, h - pad, textPaint)

        linePath.reset()
        fillPath.reset()
        for (i in 0 until n) {
            val x = SparklineScaler.xAt(i, n, w, pad)
            val y = SparklineScaler.yAt(values[i], min, max, h, pad)
            if (i == 0) {
                linePath.moveTo(x, y)
                fillPath.moveTo(x, y)
            } else {
                linePath.lineTo(x, y)
                fillPath.lineTo(x, y)
            }
        }
        // dolgu: çizgiyi alt kenara indirip kapat
        fillPath.lineTo(SparklineScaler.xAt(n - 1, n, w, pad), h - pad)
        fillPath.lineTo(SparklineScaler.xAt(0, n, w, pad), h - pad)
        fillPath.close()

        canvas.drawPath(fillPath, fillPaint)
        canvas.drawPath(linePath, linePaint)

        // son nokta üzerinde vurgulu daire + halka
        val lx = SparklineScaler.xAt(n - 1, n, w, pad)
        val ly = SparklineScaler.yAt(values[n - 1], min, max, h, pad)
        val r = 4f * density
        canvas.drawCircle(lx, ly, r + 3f * density, ringPaint)
        canvas.drawCircle(lx, ly, r, dotPaint)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val defaultH = (48 * density).toInt()
        val w = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) {
            (200 * density).toInt()
        } else {
            MeasureSpec.getSize(widthMeasureSpec)
        }
        setMeasuredDimension(w, resolveSize(defaultH, heightMeasureSpec))
    }

    companion object {
        /** Tam sayıya yakın değerleri "23", aksi halde "23.4" (veya sabit [decimalPrecision]) biçiminde döner. */
        fun formatAxisLabel(v: Float, decimalPrecision: Int? = null): String {
            if (decimalPrecision != null) return "%.${decimalPrecision}f".format(Locale.US, v)
            return if (abs(v - v.roundToInt()) < 0.05f) v.roundToInt().toString()
            else "%.1f".format(Locale.US, v)
        }

        fun formatAccessibilityDescription(
            values: List<Float>,
            decimalPrecision: Int? = null,
            emptyLabel: String,
            summaryFormat: (last: String, min: String, max: String) -> String
        ): String {
            if (values.isEmpty()) return emptyLabel
            var min = values[0]
            var max = values[0]
            for (v in values) {
                if (v < min) min = v
                if (v > max) max = v
            }
            val last = values[values.lastIndex]
            return summaryFormat(
                formatAxisLabel(last, decimalPrecision),
                formatAxisLabel(min, decimalPrecision),
                formatAxisLabel(max, decimalPrecision)
            )
        }
    }
}
