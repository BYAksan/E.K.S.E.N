package com.vision.kiosk.ui

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.vision.kiosk.AppIcon
import com.vision.kiosk.R

/** Ana ekran simgesi seçenekleri; Ayarlar ve ilk kurulum aynı sırayı kullanır. */
object AppIconRow {
    fun create(context: Context, onChanged: () -> Unit): View {
        val density = context.resources.displayMetrics.density
        fun dp(value: Int) = (value * density + 0.5f).toInt()
        val selected = AppIcon.current(context)
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        for (choice in AppIcon.entries) {
            val active = choice == selected
            val item = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(0, dp(8), 0, dp(8))
                isClickable = true
                isFocusable = true
                isSelected = active
                ThemeRes.applyInteractiveForeground(this)
                setOnClickListener {
                    if (!active) {
                        AppIcon.select(context, choice)
                        onChanged()
                    }
                }
            }
            item.addView(
                ImageView(context).apply {
                    setImageResource(choice.icon)
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                },
                LinearLayout.LayoutParams(dp(64), dp(64))
            )
            item.addView(TextView(context).apply {
                setText(choice.label)
                textSize = 13f
                setTextColor(ThemeRes.color(context, if (active) R.attr.visionAccent else R.attr.visionTextMuted))
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(0, dp(6), 0, 0)
            })
            row.addView(item, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        }
        return row
    }
}
