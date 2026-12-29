package com.vision.kiosk.ui

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.vision.kiosk.R
import com.vision.kiosk.model.VisionTheme

/** Temanın zemini (sahnesi varsa sahnesi), yazı ve vurgu rengiyle küçük bir saat örneği. */
object ThemePreview {

    fun nameOf(theme: VisionTheme): Int = when (theme) {
        VisionTheme.PAPER -> R.string.theme_paper
        VisionTheme.IVORY -> R.string.theme_ivory
        VisionTheme.MOON -> R.string.theme_moon
        VisionTheme.EMBER -> R.string.theme_ember
        VisionTheme.DUNE -> R.string.theme_dune
        VisionTheme.POSTER -> R.string.theme_poster
        VisionTheme.ORBIT -> R.string.theme_orbit
        VisionTheme.AURORA -> R.string.theme_aurora
        VisionTheme.RAIN -> R.string.theme_rain
        VisionTheme.SNOW -> R.string.theme_snow
        VisionTheme.DIAL -> R.string.theme_dial
        VisionTheme.BOARD -> R.string.theme_board
        VisionTheme.WORDS -> R.string.theme_words
        VisionTheme.OBSIDIAN -> R.string.theme_obsidian
        VisionTheme.WARM_STUDIO -> R.string.theme_warm_studio
        VisionTheme.CLASSIC_MIRROR -> R.string.theme_classic
        VisionTheme.CYBER_TERMINAL -> R.string.theme_cyber
    }

    // Eski stillerde tabletten alınmış Ayna görüntüsü gösterilir.
    private fun picture(theme: VisionTheme): Int? = when (theme) {
        VisionTheme.OBSIDIAN -> R.drawable.preview_obsidian
        VisionTheme.WARM_STUDIO -> R.drawable.preview_warm_studio
        VisionTheme.CLASSIC_MIRROR -> R.drawable.preview_classic_mirror
        VisionTheme.CYBER_TERMINAL -> R.drawable.preview_cyber_terminal
        else -> null
    }

    fun create(context: Context, theme: VisionTheme, name: String, active: Boolean, onClick: () -> Unit): View {
        fun dp(value: Int): Int = (value * context.resources.displayMetrics.density + 0.5f).toInt()
        val shown = ContextThemeWrapper(context, theme.styleRes)
        val picture = picture(theme)
        val background: Drawable = when {
            picture != null -> ContextCompat.getDrawable(context, picture)!!
            MirrorScene.has(theme) -> MirrorScene.drawable(context, theme)
            else -> GradientDrawable().apply { setColor(ThemeRes.color(shown, R.attr.visionBackground)) }
        }

        val sample = FrameLayout(context).apply {
            this.background = background
            foreground = GradientDrawable().apply {
                setStroke(dp(1), ThemeRes.color(context, R.attr.visionBorderColor))
            }
        }
        // Kendi saatini çizen stillerin önizlemesine ayrıca saat yazılmaz.
        if (picture == null && !FaceArt.draws(theme)) sample.addView(
            TextView(context).apply {
                text = "12:34"
                textSize = 26f
                setTextColor(ThemeRes.color(shown, R.attr.visionTextPrimary))
            },
            FrameLayout.LayoutParams(
                WRAP_CONTENT, WRAP_CONTENT,
                if (theme == VisionTheme.POSTER) Gravity.CENTER_VERTICAL else Gravity.CENTER_HORIZONTAL
            ).apply { if (theme == VisionTheme.POSTER) marginStart = dp(12) else topMargin = dp(16) }
        )

        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            isFocusable = true
            isSelected = active
            contentDescription = name
            setOnClickListener { onClick() }
            addView(sample, LinearLayout.LayoutParams(MATCH_PARENT, dp(84)))
            addView(TextView(context).apply {
                text = name
                textSize = 14f
                setTextColor(
                    ThemeRes.color(context, if (active) R.attr.visionTextPrimary else R.attr.visionTextMuted)
                )
                setPadding(0, dp(8), 0, dp(8))
            })
            addView(
                View(context).apply {
                    setBackgroundColor(
                        if (active) ThemeRes.color(context, R.attr.visionAccent) else Color.TRANSPARENT
                    )
                },
                LinearLayout.LayoutParams(MATCH_PARENT, dp(2))
            )
        }
    }
}
