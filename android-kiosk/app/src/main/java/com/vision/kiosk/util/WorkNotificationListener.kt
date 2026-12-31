package com.vision.kiosk.util

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.vision.kiosk.model.WorkNotificationItem
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Tabletteki Teams ve Outlook bildirimleri. Yalnız bellekte tutulur, diske yazılmaz. */
object TabletWorkNotifications {
    const val DEVICE_ID = "tablet"
    private const val MAX = 20

    private val apps = mapOf(
        "com.microsoft.teams" to "Teams",
        "com.microsoft.office.outlook" to "Outlook"
    )

    /** Gösterilecek uygulama adı; bildirim listeye alınmayacaksa null. */
    fun appFor(packageName: String, flags: Int): String? {
        // Grup özeti aynı iletiyi ikinci kez sayar; süren bildirimler arama ve eşitlemedir.
        val skip = Notification.FLAG_GROUP_SUMMARY or Notification.FLAG_ONGOING_EVENT
        return if (flags and skip != 0) null else apps[packageName]
    }

    /** Anahtar: bildirim anahtarı. Ana iş parçacığında kullanılır. */
    private val entries = LinkedHashMap<String, Pair<Long, WorkNotificationItem>>()

    var onChanged: (() -> Unit)? = null

    fun items(): List<WorkNotificationItem> =
        entries.values.sortedByDescending { it.first }.take(MAX).map { it.second }

    /** Tablette kurulu olup bildirimi buradan okunabilen uygulamaların adları. */
    fun coveredApps(context: Context): Set<String> =
        if (!hasAccess(context)) emptySet()
        else apps.filterKeys { context.packageManager.getLaunchIntentForPackage(it) != null }.values.toSet()

    /**
     * Tabletin zaten okuduğu uygulamanın PC kopyası gösterilmez: Windows bildirim merkezi
     * okunmuş iletiyi de tutar, liste eskimiş satırlarla dolar.
     */
    fun withoutPcCopies(items: List<WorkNotificationItem>, covered: Set<String>): List<WorkNotificationItem> =
        items.filter { it.deviceId == DEVICE_ID || it.app !in covered }

    fun hasAccess(context: Context): Boolean {
        val enabled = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
        val own = ComponentName(context, WorkNotificationListener::class.java)
        return enabled.orEmpty().split(':').any { ComponentName.unflattenFromString(it) == own }
    }

    /** Android bildirimini de siler; dinleyici bağlıyken atanır. */
    internal var cancelOnDevice: ((String) -> Unit)? = null

    /** Listeden elle kaldırır. */
    fun dismiss(id: String) {
        val key = entries.entries.firstOrNull { it.value.second.id == id }?.key ?: return
        cancelOnDevice?.invoke(key)
        remove(key)
    }

    /** Sayı sıfıra inince tabletteki Teams bildirimleri okunmuş sayılıp silinir. */
    fun onPcTeamsUnread(read: Boolean) {
        if (!read) return
        Handler(Looper.getMainLooper()).post {
            entries.values.map { it.second }.filter { it.app == "Teams" }.forEach { dismiss(it.id) }
        }
    }

    internal fun put(sbn: StatusBarNotification) {
        val notification = sbn.notification
        val app = appFor(sbn.packageName, notification.flags) ?: return
        val extras = notification.extras
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        if (title.isEmpty()) return
        val body = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString()?.trim().orEmpty()
        val time = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).format(Date(sbn.postTime))
        entries[sbn.key] = sbn.postTime to WorkNotificationItem(
            id = "$DEVICE_ID:${sbn.key}:${sbn.postTime}",
            deviceId = DEVICE_ID,
            deviceName = "Tablet",
            app = app,
            title = title,
            body = body.take(280),
            timestamp = time,
            focusButtonId = sbn.packageName
        )
        onChanged?.invoke()
    }

    internal fun remove(key: String) {
        if (entries.remove(key) != null) onChanged?.invoke()
    }

    internal fun clear() {
        entries.clear()
        onChanged?.invoke()
    }
}

/** Android bildirim erişimi verilince çalışır; başka uygulamaların bildirimlerine bakmaz. */
class WorkNotificationListener : NotificationListenerService() {
    override fun onListenerConnected() {
        TabletWorkNotifications.cancelOnDevice = ::cancelNotification
        activeNotifications?.forEach(TabletWorkNotifications::put)
    }

    override fun onListenerDisconnected() {
        TabletWorkNotifications.cancelOnDevice = null
        TabletWorkNotifications.clear()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) = TabletWorkNotifications.put(sbn)

    override fun onNotificationRemoved(sbn: StatusBarNotification) = TabletWorkNotifications.remove(sbn.key)
}
