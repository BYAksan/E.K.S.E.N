package com.vision.kiosk.ui

import android.content.Context
import android.graphics.Canvas
import android.util.AttributeSet
import android.view.View
import com.vision.kiosk.model.VisionTheme

/** [FaceArt] yüzünü ekrana çizer; yalnız veri değişince yenilenir. */
class FaceView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    private var art: FaceArt? = null

    var theme: VisionTheme? = null
        set(value) {
            if (field == value) return
            field = value
            art = value?.let { FaceArt(context, it) }
            invalidate()
        }

    var data: FaceArt.Data? = null
        set(value) {
            val old = field
            val same = old != null && value != null && old.date.date == value.date.date &&
                old.copy(date = value.date) == value
            field = value
            if (!same) invalidate()
        }

    override fun onDraw(canvas: Canvas) {
        val current = art ?: return
        val values = data ?: return
        contentDescription = "Saat %02d:%02d".format(values.minutes / 60, values.minutes % 60)
        canvas.save()
        val scale = height / 601f
        canvas.scale(scale, scale)
        current.draw(canvas, values, width / scale)
        canvas.restore()
    }
}
