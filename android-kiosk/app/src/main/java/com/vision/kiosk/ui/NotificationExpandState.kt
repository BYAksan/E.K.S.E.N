package com.vision.kiosk.ui

import com.vision.kiosk.model.NotificationItem
import com.vision.kiosk.model.WorkNotificationItem

/**
 * Bilgi Paneli bildirim satırlarının oturum içi genişletme durumunu tutar.
 * Kalıcı depolamaya yazılmaz; [SectionRenderTracker.NotificationsSnapshot] yenilenmelerinde korunur.
 */
class NotificationExpandState {

    private val expandedKeys = mutableSetOf<String>()

    fun isExpanded(key: String): Boolean = key in expandedKeys

    /** [key] durumunu tersine çevirir ve yeni genişletilmiş durumunu döner. */
    fun toggle(key: String): Boolean {
        return if (expandedKeys.add(key)) {
            true
        } else {
            expandedKeys.remove(key)
            false
        }
    }

    fun snapshot(): Set<String> = expandedKeys.toSet()

    companion object {
        fun homelabKey(item: NotificationItem): String = "homelab:${item.id}"

        fun workKey(item: WorkNotificationItem): String = "work:${item.deviceId}:${item.id}"

        fun maxLinesFor(expanded: Boolean): Int = if (expanded) Int.MAX_VALUE else 1

        /**
         * `hideWorkNotificationText` açıkken iş bildirimi gövdesi satır genişletilse bile gizli kalır.
         */
        fun shouldShowWorkBody(body: String, hideWorkNotificationText: Boolean): Boolean =
            !hideWorkNotificationText && body.isNotBlank()
    }
}
