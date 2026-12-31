package com.vision.kiosk.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import android.widget.CheckBox
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.vision.kiosk.R

/**
 * To-do satırlarının yuvarlak işareti. Boşken halka, işaretliyken dolu daire.
 * Renkler [setBoxColor] / [setFillColor] ile dışarıdan verilir.
 */
class TodoCheckView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density: Float = resources.displayMetrics.density

    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.8f * density
        color = ThemeRes.color(context, R.attr.visionAccent)
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = ThemeRes.color(context, R.attr.visionAccent)
    }
    var checked: Boolean = false
        set(value) {
            field = value
            updateAccessibilityState()
            invalidate()
        }

    init {
        if (importantForAccessibility == IMPORTANT_FOR_ACCESSIBILITY_AUTO) {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        }
        ViewCompat.setAccessibilityDelegate(this, object : AccessibilityDelegateCompat() {
            override fun onInitializeAccessibilityNodeInfo(
                host: View,
                info: AccessibilityNodeInfoCompat
            ) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = CheckBox::class.java.name
                info.isCheckable = true
                info.isChecked = checked
                info.stateDescription = currentStateDescription()
            }
        })
        updateAccessibilityState()
    }

    private fun currentStateDescription(): String = stateDescriptionFor(
        checked = checked,
        doneLabel = context.getString(R.string.a11y_todo_done),
        pendingLabel = context.getString(R.string.a11y_todo_pending)
    )

    private fun updateAccessibilityState() {
        ViewCompat.setStateDescription(this, currentStateDescription())
    }

    fun setBoxColor(color: Int) {
        boxPaint.color = color
        invalidate()
    }

    fun setFillColor(color: Int) {
        fillPaint.color = color
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val radius = minOf(width, height) / 2f - boxPaint.strokeWidth / 2f
        canvas.drawCircle(width / 2f, height / 2f, radius, if (checked) fillPaint else boxPaint)
    }

    companion object {
        fun stateDescriptionFor(checked: Boolean, doneLabel: String, pendingLabel: String): String =
            if (checked) doneLabel else pendingLabel
    }
}
