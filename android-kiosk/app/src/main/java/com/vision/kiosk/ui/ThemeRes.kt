package com.vision.kiosk.ui

import android.content.Context
import android.graphics.drawable.Drawable
import android.util.TypedValue

/** Tema `?attr/vision...` değerlerini çalışma zamanında çözen yardımcı. */
object ThemeRes {

    @androidx.annotation.ColorInt
    fun color(context: Context, attr: Int): Int {
        val tv = TypedValue()
        context.theme.resolveAttribute(attr, tv, true)
        return tv.data
    }

    @androidx.annotation.ColorInt
    fun color(context: Context, attr: Int, night: Boolean): Int =
        if (night) NightPalette.color(context, attr) else color(context, attr)

    fun drawable(context: Context, attr: Int): Drawable? {
        val tv = TypedValue()
        if (!context.theme.resolveAttribute(attr, tv, true)) return null
        return if (tv.resourceId != 0) context.getDrawable(tv.resourceId) else null
    }

    fun drawable(context: Context, attr: Int, night: Boolean): Drawable? =
        if (night) NightPalette.drawable(context, attr) else drawable(context, attr)

    fun bool(context: Context, attr: Int): Boolean {
        val tv = TypedValue()
        return context.theme.resolveAttribute(attr, tv, true) && tv.data != 0
    }

    /** `?attr/...` reference değerinin resource id'sini döner; çözülemezse 0. */
    fun resId(context: Context, attr: Int): Int {
        val tv = TypedValue()
        return if (context.theme.resolveAttribute(attr, tv, true)) tv.resourceId else 0
    }
}
