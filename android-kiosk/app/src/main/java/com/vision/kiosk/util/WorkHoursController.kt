package com.vision.kiosk.util

import android.app.AlarmManager
import android.app.PendingIntent
import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.vision.kiosk.data.VisionPrefs
import java.util.Calendar

/** Cihaz sahibi yetkisinin bağlandığı alıcı. Hiçbir cihaz politikası istemez. */
class WorkHoursAdminReceiver : DeviceAdminReceiver()

/** Saat gelince, açılışta ve saat değişince kuralı yeniden uygular. */
class WorkHoursReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = WorkHoursController.apply(context)
}

/**
 * Mesai dışında Teams ve Outlook'u gizler: süreçleri durur, veri ve oturum silinmez.
 * Yalnız E.K.S.E.N cihaz sahibiyse çalışır.
 */
object WorkHoursController {
    private const val TAG = "WorkHours"
    private const val RETURN_DELAY_MS = 8_000L
    private val PACKAGES = listOf("com.microsoft.teams", "com.microsoft.office.outlook")

    private fun dpm(context: Context) = context.getSystemService(DevicePolicyManager::class.java)
    private fun admin(context: Context) = ComponentName(context, WorkHoursAdminReceiver::class.java)

    fun isOwner(context: Context): Boolean = dpm(context).isDeviceOwnerApp(context.packageName)

    fun apply(context: Context) {
        val app = context.applicationContext
        if (!isOwner(app)) return
        val prefs = VisionPrefs.get(app)
        val now = Calendar.getInstance()
        val open = !prefs.workHoursEnabled ||
            WorkHours.isOpen(now, prefs.workStartMinutes, prefs.workEndMinutes)
        PACKAGES.forEach { setHidden(app, it, !open) }
        schedule(app, if (prefs.workHoursEnabled) {
            WorkHours.nextChange(now, prefs.workStartMinutes, prefs.workEndMinutes)
        } else null)
    }

    /** Uygulamaları geri getirir ve yetkiyi bırakır. */
    @Suppress("DEPRECATION")
    fun release(context: Context) {
        val app = context.applicationContext
        if (!isOwner(app)) return
        schedule(app, null)
        PACKAGES.forEach { setHidden(app, it, false) }
        dpm(app).clearDeviceOwnerApp(app.packageName)
    }

    private fun setHidden(context: Context, packageName: String, hidden: Boolean) {
        val dpm = dpm(context)
        val admin = admin(context)
        try {
            if (dpm.isApplicationHidden(admin, packageName) == hidden) return
            if (!dpm.setApplicationHidden(admin, packageName, hidden)) return
            if (!hidden) wake(context, packageName)
        } catch (e: RuntimeException) {
            Log.w(TAG, "$packageName: ${e.message}")
        }
    }

    /** "Durdurulmuş" kalan uygulama bildirim alamaz: bir kez açıp E.K.S.E.N'e döner. */
    private fun wake(context: Context, packageName: String) {
        val info = try {
            context.packageManager.getApplicationInfo(packageName, 0)
        } catch (e: PackageManager.NameNotFoundException) {
            return
        }
        if (info.flags and ApplicationInfo.FLAG_STOPPED == 0) return
        val launch = context.packageManager.getLaunchIntentForPackage(packageName) ?: return
        context.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val own = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return
        Handler(Looper.getMainLooper()).postDelayed(
            { context.startActivity(own.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) },
            RETURN_DELAY_MS
        )
    }

    private fun schedule(context: Context, at: Calendar?) {
        val alarms = context.getSystemService(AlarmManager::class.java)
        val intent = PendingIntent.getBroadcast(
            context, 0, Intent(context, WorkHoursReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        alarms.cancel(intent)
        if (at == null) return
        try {
            alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at.timeInMillis, intent)
        } catch (e: SecurityException) {
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at.timeInMillis, intent)
        }
    }
}
