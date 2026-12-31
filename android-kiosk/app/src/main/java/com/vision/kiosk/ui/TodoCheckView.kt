package com.vision.kiosk.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import android.widget.CheckBox
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.vision.kiosk.R

/**
 * To-do satırları için özel checkbox. Kare köşeli kutu çizer; işaretliyken
 * kutuyu doldurur ve tik çizer. Tema renkleri [setBoxColor] / [setFillColor]
 * ile dışarıdan verilir.
 */
class TodoCheckView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density: Float = resources.displayMetrics.density

    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val checkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.4f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = Color.WHITE
    }

    private val rect = RectF()
    private val checkPath = Path()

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

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val size = (26 * density).toInt()
        setMeasuredDimension(
            resolveSize(size, widthMeasureSpec),
            resolveSize(size, heightMeasureSpec)
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val inset = boxPaint.strokeWidth / 2f + 1f * density
        rect.set(inset, inset, width - inset, height - inset)
        val radius = 6f * density
        if (checked) {
            canvas.drawRoundRect(rect, radius, radius, fillPaint)
            val cx = width / 2f
            val cy = height / 2f
            checkPath.reset()
            checkPath.moveTo(cx - 5f * density, cy + 0.5f * density)
            checkPath.lineTo(cx - 1.2f * density, cy + 4.2f * density)
            checkPath.lineTo(cx + 5.4f * density, cy - 4f * density)
            canvas.drawPath(checkPath, checkPaint)
        } else {
            canvas.drawRoundRect(rect, radius, radius, boxPaint)
        }
    }

    companion object {
        fun stateDescriptionFor(checked: Boolean, doneLabel: String, pendingLabel: String): String =
            if (checked) doneLabel else pendingLabel
    }
}
