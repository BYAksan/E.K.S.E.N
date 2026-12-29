package com.vision.kiosk

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager

/** Ana ekrandaki uygulama simgesi. Her seçenek manifestte bir activity-alias'tır. */
enum class AppIcon(private val alias: String, val icon: Int, val label: Int) {
    TILTED("IconF", R.mipmap.ic_launcher, R.string.set_icon_tilted),
    NIGHT("IconC", R.mipmap.ic_launcher_c, R.string.set_icon_night),
    SHADOW("IconD", R.mipmap.ic_launcher_d, R.string.set_icon_shadow),
    BANDS("IconE", R.mipmap.ic_launcher_e, R.string.set_icon_bands);

    private fun component(context: Context) =
        ComponentName(context.packageName, "com.vision.kiosk.$alias")

    private fun isEnabled(context: Context): Boolean =
        when (context.packageManager.getComponentEnabledSetting(component(context))) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
            PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> this == TILTED
            else -> false
        }

    private fun setEnabled(context: Context, enabled: Boolean) {
        context.packageManager.setComponentEnabledSetting(
            component(context),
            if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP
        )
    }

    companion object {
        fun current(context: Context): AppIcon = entries.firstOrNull { it.isEnabled(context) } ?: TILTED

        /** Önce yenisi açılır ki uygulama hiçbir an simgesiz kalmasın. */
        fun select(context: Context, choice: AppIcon) {
            choice.setEnabled(context, true)
            entries.filter { it != choice }.forEach { it.setEnabled(context, false) }
        }
    }
}
