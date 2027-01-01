package com.vision.kiosk.ui

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.InsetDrawable
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.TextView
import androidx.annotation.StyleRes
import androidx.appcompat.view.ContextThemeWrapper
import com.vision.kiosk.R
import kotlin.math.roundToInt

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

    /**
     * Tema drawable'ını dikey [verticalInsetDp] boşluğuyla sarar.
     * 48dp dokunma hedefi içinde görsel olarak daha kompakt çip/rozet çizmek için kullanılır.
     */
    fun insetDrawable(context: Context, attr: Int, verticalInsetDp: Int, night: Boolean = false): Drawable? {
        val base = drawable(context, attr, night) ?: return null
        val insetPx = (verticalInsetDp * context.resources.displayMetrics.density).roundToInt()
        if (insetPx <= 0) return base
        return InsetDrawable(base, 0, insetPx, 0, insetPx)
    }

    /** Aktif tema rengine uyumlu sınırlı veya sınırsız ön plan dalga/odak drawable'ını döner. */
    fun selectableForeground(context: Context, borderless: Boolean = false): Drawable? {
        val attr = if (borderless) {
            android.R.attr.selectableItemBackgroundBorderless
        } else {
            android.R.attr.selectableItemBackground
        }
        val tv = TypedValue()
        if (!context.theme.resolveAttribute(attr, tv, true)) return null
        return if (tv.resourceId != 0) context.getDrawable(tv.resourceId) else null
    }

    /** Aktif tema rengine uyumlu sınırsız ön plan dalga/odak drawable'ını döner. */
    fun selectableBorderlessForeground(context: Context): Drawable? {
        val tv = TypedValue()
        if (!context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true)) return null
        return if (tv.resourceId != 0) context.getDrawable(tv.resourceId) else null
    }

    /**
     * Programatik oluşturulan etkileşimli görünümlere tema uyumlu ön plan dalga geri bildirimi ekler.
     * [clipToBackgroundOutline] true ise dalga efekti arka planın yuvarlatılmış köşelerine kırpılır.
     * [borderless] true ise sınırsız (borderless) dalga efekti uygulanır.
     */
    fun applyInteractiveForeground(
        view: View,
        clipToBackgroundOutline: Boolean = false,
        borderless: Boolean = false
    ) {
        if (view.foreground == null) {
            view.foreground = selectableForeground(view.context, borderless = borderless)
        }
        if (clipToBackgroundOutline) {
            applyClipToOutline(view)
        }
    }

    /** API 26–30 dahil tüm sürümlerde arka plan şekline kırpmayı etkinleştirir. */
    fun applyClipToOutline(vararg views: View) {
        for (v in views) {
            v.outlineProvider = ViewOutlineProvider.BACKGROUND
            v.clipToOutline = true
        }
    }

    fun bool(context: Context, attr: Int): Boolean {
        val tv = TypedValue()
        return context.theme.resolveAttribute(attr, tv, true) && tv.data != 0
    }

    /** `?attr/...` reference değerinin resource id'sini döner; çözülemezse 0. */
    fun resId(context: Context, attr: Int): Int {
        val tv = TypedValue()
        return if (context.theme.resolveAttribute(attr, tv, true)) tv.resourceId else 0
    }

    /** Aktif tema tek aralıklı yazı tipi kullanıyorsa görünüm ağacına uygular. */
    fun applyMonospaceIfNeeded(context: Context, view: View) {
        if (!bool(context, R.attr.visionIsMonospace)) return
        applyMonospaceRecursive(view)
    }

    /** Görünüm ağacındaki tüm [TextView] bileşenlerine tek aralıklı yazı tipini uygular. */
    fun applyMonospaceRecursive(view: View) {
        if (view is TextView) view.typeface = Typeface.MONOSPACE
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                applyMonospaceRecursive(view.getChildAt(i))
            }
        }
    }
    /** Diyalog teması: gece modunda `ThemeOverlay.Vision.Dialog.Night`, gündüzde aktif tema overlay'i. */
    @StyleRes
    fun dialogThemeRes(context: Context, night: Boolean): Int =
        if (night) R.style.ThemeOverlay_Vision_Dialog_Night else resId(context, R.attr.visionDialogTheme)

    /** Gece modunda `Theme.Vision.Night` ile sarmalanmış bağlam, gündüzde özgün bağlam döner. */
    fun themedContext(context: Context, night: Boolean): Context =
        if (night) ContextThemeWrapper(context, R.style.Theme_Vision_Night) else context
}
