package com.vision.kiosk.ui

import android.content.Context
import android.graphics.RectF
import android.graphics.PixelFormat
import android.graphics.ColorFilter
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.util.LruCache
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat
import com.vision.kiosk.R
import com.vision.kiosk.databinding.LayoutMagicMirrorBinding
import com.vision.kiosk.model.VisionTheme
import java.lang.ref.WeakReference
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.random.Random

/**
 * Sahneli temaların Ayna zemini. Sahne bir kez bitmap'e çizilir ve öyle kalır:
 * animasyon yok, saat değişince yeniden hesaplanmaz.
 */
object MirrorScene {

    /** Gün şeridinin sahne üstündeki renkleri. */
    data class Strip(val ink: Int, val muted: Int, val track: Int, val day: Int)

    /** Tasarım ölçüsü; çizim buna göre yazılıp ekrana ölçeklenir. */
    private const val W = 1006f
    private const val H = 601f

    fun has(theme: VisionTheme) = theme == VisionTheme.MOON || theme == VisionTheme.EMBER ||
        theme == VisionTheme.DUNE || theme == VisionTheme.POSTER || SceneMotion.moves(theme) || FaceArt.draws(theme)

    private fun strip(theme: VisionTheme): Strip? = when (theme) {
        VisionTheme.MOON -> Strip(c("#F1ECDD"), c("#8A93AD"), c("#1C2744"), c("#E6C882"))
        VisionTheme.EMBER -> Strip(c("#FFF3E4"), c("#A8968A"), c("#33251E"), c("#F58A45"))
        VisionTheme.DUNE -> Strip(c("#FFFFFF"), c("#B9BFD6"), c("#2A355A"), c("#F5C98A"))
        VisionTheme.POSTER -> Strip(c("#15161A"), c("#5C5D64"), c("#D8D7D0"), c("#C8331F"))
        VisionTheme.ORBIT -> Strip(c("#F6F1E4"), c("#8B8D96"), c("#1C1E26"), c("#FFB55A"))
        VisionTheme.AURORA -> Strip(c("#F2FAF7"), c("#7F93A0"), c("#12263A"), c("#47F0B0"))
        VisionTheme.RAIN -> Strip(c("#F4F8FB"), c("#8496A5"), c("#22313E"), c("#FFB347"))
        VisionTheme.SNOW -> Strip(c("#17283A"), c("#56687A"), c("#C7D2DD"), c("#C2532F"))
        VisionTheme.BOARD -> Strip(c("#F4F1E8"), c("#8F8B80"), c("#2A2926"), c("#F2B63C"))
        else -> null
    }

    internal data class AppliedKey(
        val theme: VisionTheme,
        val night: Boolean,
        val widthPixels: Int,
        val heightPixels: Int,
        val today: String,
        val clockTextSize: Float
    )

    internal class ApplyGuard {
        private var lastTarget: WeakReference<Any>? = null
        private var lastKey: AppliedKey? = null

        fun shouldApply(target: Any, key: AppliedKey): Boolean {
            if (lastTarget?.get() === target && lastKey == key) return false
            lastTarget = WeakReference(target)
            lastKey = key
            return true
        }
    }

    internal const val PREVIEW_CACHE_MAX_BYTES = 6 * 1024 * 1024

    private var cache: Pair<String, Bitmap>? = null
    private val applyGuard = ApplyGuard()

    private val previewCache: LruCache<String, Bitmap> by lazy {
        object : LruCache<String, Bitmap>(PREVIEW_CACHE_MAX_BYTES) {
            override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount.coerceAtLeast(1)
        }
    }

    private val previewPosterDateCache = PosterDateCache()

    internal fun usesFullscreenBitmap(theme: VisionTheme): Boolean =
        has(theme) && theme != VisionTheme.POSTER

    internal fun previewCacheKey(
        theme: VisionTheme,
        width: Int,
        height: Int,
        dayKeyProvider: () -> String = ::today
    ): String {
        val w = width.coerceAtLeast(1)
        val h = height.coerceAtLeast(1)
        return if (theme == VisionTheme.POSTER) {
            "${theme.key}-${w}x${h}-${dayKeyProvider()}"
        } else {
            "${theme.key}-${w}x${h}"
        }
    }

    fun drawable(context: Context, theme: VisionTheme, width: Int = 402, height: Int = 240): Drawable {
        val w = width.coerceAtLeast(1)
        val h = height.coerceAtLeast(1)
        val key = previewCacheKey(theme, w, h)
        val bitmap = previewCache.get(key) ?: renderPreview(context, theme, w, h).also {
            previewCache.put(key, it)
        }
        return BitmapDrawable(context.resources, bitmap)
    }

    private fun renderPreview(context: Context, theme: VisionTheme, width: Int, height: Int): Bitmap =
        render(context, theme, width, height).also {
            if (SceneMotion.moves(theme)) {
                val canvas = Canvas(it)
                canvas.scale(it.width / W, it.height / H)
                SceneMotion(theme).draw(canvas, 7f)
            }
            if (FaceArt.draws(theme)) {
                val canvas = Canvas(it)
                canvas.scale(it.width / W, it.height / H)
                FaceArt(context, theme).draw(canvas, FaceArt.SAMPLE)
            }
        }

    /** Ayna ekranına sahneyi, saat ışığını ve şerit renklerini uygular. */
    fun apply(mm: LayoutMagicMirrorBinding, theme: VisionTheme, night: Boolean) {
        val context = mm.root.context
        val m = context.resources.displayMetrics
        val day = today()
        val appliedKey = AppliedKey(
            theme = theme,
            night = night,
            widthPixels = m.widthPixels,
            heightPixels = m.heightPixels,
            today = day,
            clockTextSize = mm.mmClockHour.textSize
        )
        if (!applyGuard.shouldApply(mm.root, appliedKey)) return

        val show = has(theme) && !night
        mm.mmScene.visibility = if (show) View.VISIBLE else View.GONE
        if (show) {
            if (!usesFullscreenBitmap(theme)) {
                mm.mmScene.background = PosterDrawable(context)
            } else {
                val key = "${theme.key}-${m.widthPixels}x${m.heightPixels}-$day"
                val bitmap = cache?.takeIf { it.first == key }?.second
                    ?: render(context, theme, m.widthPixels, m.heightPixels).also { cache = key to it }
                // Sol menü açılınca alan daralır; yuvarlaklar ezilmesin diye sahne esnetilmez.
                mm.mmScene.background = when (theme) {
                    VisionTheme.MOON, VisionTheme.DUNE -> RightAnchored(bitmap)
                    else -> BitmapDrawable(context.resources, bitmap)
                }
            }
        } else {
            mm.mmScene.background = null
        }
        mm.mmScene.theme = theme.takeIf { show && SceneMotion.moves(it) }
        mm.mmDayStrip.scenePalette = strip(theme)

        // Kendi yüzünü çizen stillerde hazır saat, tarih ve hava gizlenir; gece sade saat döner.
        val face = show && FaceArt.draws(theme)
        mm.mmFace.theme = theme.takeIf { face }
        mm.mmFace.visibility = if (face) View.VISIBLE else View.GONE
        val plain = if (face) View.INVISIBLE else View.VISIBLE
        mm.mmClockRow.visibility = plain
        mm.mmDate.visibility = plain
        mm.mmLocationWeatherRow.visibility = plain
        mm.mmDayStrip.visibility = if (face && theme != VisionTheme.BOARD) View.INVISIBLE else View.VISIBLE
        mm.mmDayStrip.showNext = !(face && theme == VisionTheme.BOARD)

        // Kor: saatte bakır geçişi (sıcak hale sahnenin içinde).
        val glow = theme == VisionTheme.EMBER && !night
        for (digit in listOf(mm.mmClockHour, mm.mmClockColon, mm.mmClockMinute)) {
            if (glow) {
                val size = digit.textSize
                digit.paint.shader = LinearGradient(
                    0f, size * 0.3f, 0f, size * 1.15f,
                    intArrayOf(c("#FFF3E4"), c("#F4C49A"), c("#D2642C")), null, Shader.TileMode.CLAMP
                )
            } else {
                digit.paint.shader = null
            }
            digit.invalidate()
        }
    }

    /** Afiş saati alt alta dizer, Kumul saati güneşten uzağa alır; diğerleri ortada kalır. */
    fun layoutClock(mm: LayoutMagicMirrorBinding, theme: VisionTheme, clockDp: Float) {
        val density = mm.root.resources.displayMetrics.density
        fun dp(v: Float) = (v * density).toInt()
        val row = mm.mmClockRow
        val params = row.layoutParams as FrameLayout.LayoutParams
        val poster = theme == VisionTheme.POSTER

        row.orientation = if (poster) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        mm.mmClockColon.visibility = if (poster) View.GONE else View.VISIBLE
        params.gravity = if (poster) Gravity.START or Gravity.CENTER_VERTICAL else Gravity.CENTER
        params.bottomMargin = dp(
            when {
                poster -> 56f
                theme == VisionTheme.DUNE -> 100f
                else -> 32f
            }
        )
        params.rightMargin = if (theme == VisionTheme.DUNE) dp(80f) else 0
        params.leftMargin = if (poster) dp(24f) else 0
        row.layoutParams = params

        val minute = mm.mmClockMinute.layoutParams as LinearLayout.LayoutParams
        minute.topMargin = if (poster) dp(-clockDp * 0.6f) else 0
        mm.mmClockMinute.layoutParams = minute

        if (poster) {
            val jost = ResourcesCompat.getFont(mm.root.context, R.font.jost)
            fun weigh(view: TextView, weight: Int) {
                view.typeface = jost
                // Aynı ayar iki kez verilirse TextView atlar; yazı tipi yenilendiği için önce sıfırla.
                view.fontVariationSettings = ""
                view.fontVariationSettings = "'wght' $weight"
                view.setTextSize(TypedValue.COMPLEX_UNIT_DIP, clockDp * 1.05f)
                view.letterSpacing = -0.03f
            }
            weigh(mm.mmClockHour, 600)
            weigh(mm.mmClockMinute, 200)
        }
    }

    private fun today() = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())

    private fun c(hex: String) = Color.parseColor(hex)

    private fun render(context: Context, theme: VisionTheme, width: Int, height: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(width.coerceAtLeast(1), height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.scale(width / W, height / H)
        when (theme) {
            VisionTheme.MOON -> moon(canvas)
            VisionTheme.EMBER -> ember(canvas)
            VisionTheme.DUNE -> dune(canvas)
            VisionTheme.POSTER -> poster(context, canvas)
            VisionTheme.ORBIT -> orbit(canvas)
            VisionTheme.AURORA -> canvas.vertical(0f, H, c("#030814"), c("#0B1E2E"))
            VisionTheme.RAIN -> rainGlass(canvas)
            VisionTheme.SNOW -> snowField(canvas)
            VisionTheme.DIAL -> {
                canvas.drawColor(c("#050505"))
                canvas.glow(503f, 300f, 420f, c("#FF15130F"), c("#00050505"))
            }
            VisionTheme.BOARD -> canvas.drawColor(c("#101010"))
            VisionTheme.WORDS -> {
                canvas.drawColor(c("#08070A"))
                canvas.glow(503f, 300f, 520f, c("#FF17151A"), c("#0008070A"))
            }
            else -> Unit
        }
        return bitmap
    }

    private fun paint(color: Int = Color.BLACK) = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
        this.color = color
    }

    private fun Canvas.vertical(top: Float, bottom: Float, vararg colors: Int) {
        val p = paint()
        p.shader = LinearGradient(0f, top, 0f, bottom, colors, null, Shader.TileMode.CLAMP)
        drawRect(0f, 0f, W, H, p)
    }

    private fun Canvas.glow(x: Float, y: Float, radius: Float, vararg colors: Int) {
        val p = paint()
        p.shader = RadialGradient(x, y, radius, colors, null, Shader.TileMode.CLAMP)
        drawCircle(x, y, radius, p)
    }

    private fun moon(canvas: Canvas) {
        canvas.vertical(0f, H, c("#060A16"), c("#0C1429"), c("#24375C"))
        canvas.glow(890f, 138f, 330f, c("#57C9D6F5"), c("#1F8FA6DA"), c("#008FA6DA"))
        val random = Random(4)
        val star = paint(c("#F1ECDD"))
        repeat(90) {
            star.alpha = random.nextInt(40, 175)
            canvas.drawCircle(
                random.nextInt(20, 996).toFloat(), random.nextInt(80, 370).toFloat(),
                listOf(0.8f, 0.8f, 1.2f, 1.7f).random(random), star
            )
        }
        // Hilal: dolunaydan kaydırılmış bir daire silinir.
        val layer = canvas.saveLayer(840f, 90f, 940f, 190f, null)
        canvas.drawCircle(890f, 138f, 40f, paint(c("#F1E7C8")))
        canvas.drawCircle(909f, 124f, 36f, paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) })
        canvas.restoreToCount(layer)
        hill(canvas, c("#0B1327"), 446f, 250f to 400f, 360f to 470f, 520f to 440f, 830f to 392f, W to 432f)
        hill(canvas, c("#070C1A"), 486f, 280f to 446f, 430f to 508f, 620f to 478f, 880f to 456f, W to 484f)
    }

    /** İki kübik eğriden oluşan sırt; alt kenara kadar doldurulur. */
    private fun hill(
        canvas: Canvas, color: Int, startY: Float,
        a: Pair<Float, Float>, b: Pair<Float, Float>, mid: Pair<Float, Float>,
        d: Pair<Float, Float>, end: Pair<Float, Float>, fill: Paint = paint(color)
    ) {
        val path = Path().apply {
            moveTo(0f, startY)
            cubicTo(a.first, a.second, b.first, b.second, mid.first, mid.second)
            cubicTo(2 * mid.first - b.first, 2 * mid.second - b.second, d.first, d.second, end.first, end.second)
            lineTo(W, H)
            lineTo(0f, H)
            close()
        }
        canvas.drawPath(path, fill)
    }

    private fun ember(canvas: Canvas) {
        canvas.drawColor(c("#131110"))
        canvas.glow(560f, 720f, 520f, c("#C0FF7A2F"), c("#52A83A12"), c("#00A83A12"))
        canvas.glow(503f, 262f, 270f, c("#4DE86A2A"), c("#1FE86A2A"), c("#00E86A2A"))
        val random = Random(7)
        val spark = paint(c("#FFB070"))
        repeat(60) {
            val x = 560f + (random.nextFloat() + random.nextFloat() + random.nextFloat() - 1.5f) * 420f
            val y = H - random.nextFloat() * random.nextFloat() * 260f
            spark.alpha = random.nextInt(50, 215)
            canvas.drawCircle(x, y, listOf(1f, 1.4f, 2f, 2.6f).random(random), spark)
        }
    }

    private fun dune(canvas: Canvas) {
        canvas.vertical(0f, H, c("#F3EBDA"), c("#F0D2A8"), c("#E7A878"))
        canvas.glow(800f, 262f, 230f, c("#E6FFF6DC"), c("#00FFF6DC"))
        canvas.drawCircle(800f, 262f, 84f, paint(c("#FBF0D2")))
        fun band(top: Float, from: String, to: String) = paint().apply {
            shader = LinearGradient(0f, top, 0f, H, c(from), c(to), Shader.TileMode.CLAMP)
        }
        hill(canvas, 0, 360f, 200f to 290f, 380f to 380f, 540f to 352f, 840f to 270f, W to 330f,
            band(300f, "#E3A771", "#C9825A"))
        hill(canvas, 0, 420f, 230f to 378f, 420f to 468f, 640f to 420f, 890f to 372f, W to 400f,
            band(390f, "#A96A55", "#6E4A55"))
        hill(canvas, 0, 470f, 300f to 420f, 470f to 500f, 700f to 474f, 920f to 450f, W to 468f,
            band(450f, "#35426B", "#172039"))
    }

    private fun orbit(canvas: Canvas) {
        canvas.drawColor(c("#08090D"))
        canvas.glow(503f, 262f, 330f, c("#38FFB55A"), c("#00FFB55A"))
        val random = Random(13)
        val star = paint(c("#E9E4D8"))
        repeat(70) {
            star.alpha = random.nextInt(38, 128)
            canvas.drawCircle(
                random.nextInt(16, 990).toFloat(), random.nextInt(80, 480).toFloat(),
                if (random.nextBoolean()) 0.8f else 1.2f, star
            )
        }
        val ring = paint(c("#E9E4D8")).apply { style = Paint.Style.STROKE; strokeWidth = 1f; alpha = 36 }
        for ((rx, ry) in listOf(250f to 92f, 330f to 135f, 408f to 180f)) {
            canvas.drawOval(503f - rx, 262f - ry, 503f + rx, 262f + ry, ring)
        }
    }

    /** Şehir ışıkları ve camda duran damlalar; akan yağmur [SceneMotion]'da. */
    private fun rainGlass(canvas: Canvas) {
        canvas.vertical(0f, H, c("#0C1219"), c("#1B2630"))
        val random = Random(15)
        val lights = intArrayOf(c("#FFB347"), c("#FF7A59"), c("#6EC6FF"), c("#FFD98A"), c("#7BE0C3"))
        repeat(34) {
            val color = lights[random.nextInt(lights.size)]
            val soft = (color and 0x00FFFFFF) or (random.nextInt(60, 135) shl 24)
            canvas.glow(
                random.nextInt(16, 990).toFloat(), random.nextInt(330, 500).toFloat(),
                random.nextInt(20, 44).toFloat(), soft, soft, color and 0x00FFFFFF
            )
        }
        val drop = paint(c("#DDEBF5")).apply { alpha = 42 }
        val shine = paint(Color.WHITE).apply { alpha = 200 }
        repeat(46) {
            val x = random.nextInt(16, 990).toFloat()
            val y = random.nextInt(70, 480).toFloat()
            val r = random.nextInt(2, 6).toFloat()
            canvas.drawCircle(x, y, r, drop)
            canvas.drawCircle(x - r * 0.3f, y - r * 0.35f, r * 0.3f, shine)
        }
    }

    private fun snowField(canvas: Canvas) {
        canvas.vertical(0f, H, c("#A9BCD0"), c("#E6ECF2"))
        hill(canvas, c("#D3DDE8"), 430f, 260f to 380f, 400f to 450f, 560f to 420f, 860f to 380f, W to 420f)
        fun tree(x: Float, y: Float, h: Float, color: Int) {
            val p = paint(color)
            for (i in 0 until 3) {
                val top = y - h + i * h * 0.22f
                val half = h * (0.16f + 0.07f * i)
                val path = Path().apply {
                    moveTo(x, top); lineTo(x + half, top + h * 0.42f); lineTo(x - half, top + h * 0.42f); close()
                }
                canvas.drawPath(path, p)
            }
        }
        val pine = c("#2E4257")
        tree(160f, 455f, 170f, pine); tree(215f, 470f, 110f, pine)
        tree(890f, 450f, 210f, pine); tree(955f, 468f, 130f, pine); tree(835f, 462f, 95f, pine)
        hill(canvas, c("#F4F7FA"), 462f, 280f to 420f, 430f to 500f, 640f to 462f, 900f to 440f, W to 462f)
        tree(700f, 474f, 54f, c("#3A5068"))
        canvas.drawRect(388f, 438f, 450f, 480f, paint(c("#46392F")))
        canvas.drawPath(Path().apply { moveTo(380f, 442f); lineTo(419f, 408f); lineTo(458f, 442f); close() }, paint(c("#FBFCFD")))
        canvas.glow(412f, 459f, 34f, c("#59FFC15E"), c("#00FFC15E"))
        canvas.drawRect(405f, 452f, 419f, 466f, paint(c("#FFC15E")))
    }

    /** Sağa yaslı, oranı bozulmadan çizer; daralan alanda soldan kırpılır. */
    private class RightAnchored(private val bitmap: Bitmap) : Drawable() {
        private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        override fun draw(canvas: Canvas) {
            val width = bounds.height().toFloat() * bitmap.width / bitmap.height
            canvas.drawBitmap(
                bitmap, null,
                RectF(bounds.right - width, bounds.top.toFloat(), bounds.right.toFloat(), bounds.bottom.toFloat()),
                paint
            )
        }
        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(colorFilter: ColorFilter?) = Unit
        @Deprecated("Deprecated in Java")
        override fun getOpacity() = PixelFormat.OPAQUE
    }

    /** Afiş tarih metinlerini takvim gününe göre önbellekler; aynı gün içinde yeni nesne ayırmaz. */
    internal class PosterDateCache(
        private val nowMillis: () -> Long = System::currentTimeMillis,
        private val timeZoneProvider: () -> TimeZone = TimeZone::getDefault
    ) {
        private val locale = Locale("tr", "TR")
        private val dayNameFormat = SimpleDateFormat("EEEE", locale)
        private val dayNumberFormat = SimpleDateFormat("d", locale)
        private val calendar = Calendar.getInstance()
        private val reusableDate = Date()

        private var cachedYear = -1
        private var cachedDayOfYear = -1

        var dayName: String = ""
            private set
        var dayNumber: String = ""
            private set
        var formatCount: Int = 0
            private set

        fun refreshIfNeeded(nowMs: Long = nowMillis()) {
            val tz = timeZoneProvider()
            if (calendar.timeZone != tz) {
                calendar.timeZone = tz
                dayNameFormat.timeZone = tz
                dayNumberFormat.timeZone = tz
            }
            calendar.timeInMillis = nowMs
            val year = calendar.get(Calendar.YEAR)
            val dayOfYear = calendar.get(Calendar.DAY_OF_YEAR)
            if (year != cachedYear || dayOfYear != cachedDayOfYear) {
                cachedYear = year
                cachedDayOfYear = dayOfYear
                reusableDate.time = nowMs
                dayName = dayNameFormat.format(reusableDate)
                dayNumber = dayNumberFormat.format(reusableDate)
                formatCount++
            }
        }
    }

    /** Afiş her genişlikte yeniden yerleşir: daire ve çizgiler sağ kenarla birlikte kayar. */
    private class PosterDrawable(context: Context) : Drawable() {
        private val bgColor = c("#F2F1EC")
        private val sunPaint = paint(c("#C8331F"))
        private val gridLinePaint = paint(c("#15161A")).apply { alpha = 20 }
        private val ruleLinePaint = paint(c("#15161A"))
        private val jost = ResourcesCompat.getFont(context, R.font.jost)
        private val dayNamePaint = paint(c("#FFF4EA")).apply {
            typeface = jost
            textAlign = Paint.Align.CENTER
            textSize = 32f
            fontVariationSettings = "'wght' 300"
        }
        private val dayNumberPaint = paint(c("#FFF4EA")).apply {
            typeface = jost
            textAlign = Paint.Align.CENTER
            textSize = 96f
            fontVariationSettings = "'wght' 600"
        }
        private val dateCache = PosterDateCache()

        override fun draw(canvas: Canvas) {
            val scale = bounds.height() / H
            if (scale <= 0f) return
            dateCache.refreshIfNeeded()
            canvas.save()
            canvas.scale(scale, scale)
            drawPoster(
                canvas = canvas,
                w = bounds.width() / scale,
                bgColor = bgColor,
                sunPaint = sunPaint,
                gridLinePaint = gridLinePaint,
                ruleLinePaint = ruleLinePaint,
                dayNamePaint = dayNamePaint,
                dayNumberPaint = dayNumberPaint,
                dayName = dateCache.dayName,
                dayNumber = dateCache.dayNumber
            )
            canvas.restore()
        }
        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(colorFilter: ColorFilter?) = Unit
        @Deprecated("Deprecated in Java")
        override fun getOpacity() = PixelFormat.OPAQUE
    }

    private fun drawPoster(
        canvas: Canvas,
        w: Float,
        bgColor: Int,
        sunPaint: Paint,
        gridLinePaint: Paint,
        ruleLinePaint: Paint,
        dayNamePaint: Paint,
        dayNumberPaint: Paint,
        dayName: String,
        dayNumber: String
    ) {
        val sun = w - 226f
        canvas.drawColor(bgColor)
        canvas.drawCircle(sun, 270f, 162f, sunPaint)
        var x = 48f
        while (x < w) {
            canvas.drawRect(x, 0f, x + 1f, H, gridLinePaint)
            x += 103f
        }
        canvas.drawRect(48f, 80f, w - 48f, 83f, ruleLinePaint)
        // Alttaki çizgi, günlük cetvelin üstündeki sıradaki iş yazısından yukarıda kalmalı.
        canvas.drawRect(48f, 448f, w - 48f, 449f, ruleLinePaint)
        canvas.drawText(dayName, sun, 246f, dayNamePaint)
        canvas.drawText(dayNumber, sun, 336f, dayNumberPaint)
    }

    private fun poster(context: Context, canvas: Canvas, w: Float = W) {
        val jost = ResourcesCompat.getFont(context, R.font.jost)
        previewPosterDateCache.refreshIfNeeded()
        drawPoster(
            canvas = canvas,
            w = w,
            bgColor = c("#F2F1EC"),
            sunPaint = paint(c("#C8331F")),
            gridLinePaint = paint(c("#15161A")).apply { alpha = 20 },
            ruleLinePaint = paint(c("#15161A")),
            dayNamePaint = paint(c("#FFF4EA")).apply {
                typeface = jost
                textAlign = Paint.Align.CENTER
                textSize = 32f
                fontVariationSettings = "'wght' 300"
            },
            dayNumberPaint = paint(c("#FFF4EA")).apply {
                typeface = jost
                textAlign = Paint.Align.CENTER
                textSize = 96f
                fontVariationSettings = "'wght' 600"
            },
            dayName = previewPosterDateCache.dayName,
            dayNumber = previewPosterDateCache.dayNumber
        )
    }
}
