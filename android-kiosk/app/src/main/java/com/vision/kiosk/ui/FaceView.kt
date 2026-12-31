package com.vision.kiosk.ui

import android.content.Context
import android.graphics.Canvas
import android.util.AttributeSet
import android.view.View
import com.vision.kiosk.model.VisionTheme
import java.util.Locale

/** [FaceArt] yüzünü ekrana çizer; yalnız veri değişince yenilenir. */
class FaceView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    private var art: FaceArt? = null
    private var lastAnnouncedMinutes: Int = NO_ANNOUNCED_MINUTES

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
            if (value == null) {
                if (lastAnnouncedMinutes != NO_ANNOUNCED_MINUTES) {
                    lastAnnouncedMinutes = NO_ANNOUNCED_MINUTES
                    contentDescription = null
                }
            } else if (shouldUpdateClockDescription(lastAnnouncedMinutes, value.minutes)) {
                lastAnnouncedMinutes = value.minutes
                contentDescription = formatClockDescription(value.minutes)
            }
            if (!same) invalidate()
        }

    override fun onDraw(canvas: Canvas) {
        val current = art ?: return
        val values = data ?: return
        canvas.save()
        val scale = height / 601f
        canvas.scale(scale, scale)
        current.draw(canvas, values, width / scale)
        canvas.restore()
    }

    companion object {
        const val NO_ANNOUNCED_MINUTES = -1

        fun shouldUpdateClockDescription(lastMinutes: Int, newMinutes: Int): Boolean =
            lastMinutes != newMinutes

        fun formatClockDescription(minutes: Int): String =
            "Saat %02d:%02d".format(Locale.US, minutes / 60, minutes % 60)
    }
}
