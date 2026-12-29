package com.vision.kiosk.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import com.vision.kiosk.R
import com.vision.kiosk.data.Locations
import com.vision.kiosk.data.Place
import com.vision.kiosk.data.Province

/**
 * İl → ilçe seçimi ve arama. Arama kutusu yerinde kalır, yalnız altındaki liste yenilenir
 * (klavye kapanmaz). Kurulum ekranı ve Ayarlar aynı seçiciyi kullanır.
 */
class LocationPicker(
    private val context: Context,
    private val selectedProvince: String,
    private val selectedName: String,
    private val onPick: (Place) -> Unit
) {
    private val provinces = Locations.load(context)
    private val results = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private var open: Province? = provinces.firstOrNull { it.name == selectedProvince }
    private var query = ""

    fun attach(parent: LinearLayout) {
        val field = EditText(context).apply {
            setHint(R.string.location_search_hint)
            setTextColor(color(R.attr.visionTextPrimary))
            setHintTextColor(color(R.attr.visionTextMuted))
            backgroundTintList = ColorStateList.valueOf(color(R.attr.visionBorderColor))
            textSize = 16f
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_ACTION_SEARCH
        }
        field.doAfterTextChanged {
            query = it.toString()
            fill()
        }
        parent.addView(field, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        parent.addView(results, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        fill()
    }

    private fun fill() {
        results.removeAllViews()
        val province = open
        when {
            query.trim().length >= 2 -> {
                val found = Locations.search(provinces, query)
                if (found.isEmpty()) note(context.getString(R.string.location_none))
                grid(found, 2, {
                    if (it.label == it.province.name) it.label else "${it.label} · ${it.province.name}"
                }, { it.province.name == selectedProvince && it.label == selectedName }, onPick)
            }
            province == null -> grid(provinces, 4, { it.name }, { it.name == selectedProvince }) {
                open = it
                fill()
            }
            else -> {
                results.addView(
                    cell("‹ " + context.getString(R.string.location_all_fmt, province.name), false) {
                        open = null
                        fill()
                    }.apply { setTextColor(color(R.attr.visionAccent)) }
                )
                grid(
                    province.districts.map { Place(province, it) }, 4, { it.district.name },
                    { province.name == selectedProvince && it.label == selectedName }, onPick
                )
            }
        }
    }

    private fun <T> grid(
        items: List<T>,
        columns: Int,
        label: (T) -> String,
        selected: (T) -> Boolean,
        click: (T) -> Unit
    ) {
        for (line in items.chunked(columns)) {
            val row = LinearLayout(context)
            for (index in 0 until columns) {
                val item = line.getOrNull(index)
                val view = if (item == null) View(context) else {
                    val active = selected(item)
                    LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        addView(cell(label(item), active) { click(item) })
                        addView(
                            View(context).apply {
                                setBackgroundColor(if (active) color(R.attr.visionAccent) else Color.TRANSPARENT)
                            },
                            LinearLayout.LayoutParams(MATCH_PARENT, dp(2))
                        )
                    }
                }
                row.addView(
                    view,
                    LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { if (index > 0) marginStart = dp(8) }
                )
            }
            results.addView(row)
        }
    }

    private fun cell(label: String, active: Boolean, click: () -> Unit) = TextView(context).apply {
        text = label
        textSize = 16f
        setTextColor(color(if (active) R.attr.visionTextPrimary else R.attr.visionTextMuted))
        gravity = Gravity.CENTER_VERTICAL
        minHeight = dp(46)
        isClickable = true
        isFocusable = true
        isSelected = active
        setOnClickListener { click() }
    }

    private fun note(message: String) {
        results.addView(TextView(context).apply {
            text = message
            textSize = 14f
            setTextColor(color(R.attr.visionTextMuted))
            setPadding(0, dp(12), 0, 0)
        })
    }

    private fun color(attr: Int) = ThemeRes.color(context, attr)

    private fun dp(value: Int): Int = (value * context.resources.displayMetrics.density + 0.5f).toInt()
}
