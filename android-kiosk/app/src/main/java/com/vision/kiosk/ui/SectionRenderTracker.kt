package com.vision.kiosk.ui

import com.vision.kiosk.model.ActionItem
import com.vision.kiosk.model.HostMetrics
import com.vision.kiosk.model.NotificationItem
import com.vision.kiosk.model.ScreenMode
import com.vision.kiosk.model.ServiceItem
import com.vision.kiosk.model.TodoItem
import com.vision.kiosk.model.WorkNotificationItem

/**
 * Ana ekran sekmeleri ve veri bölümleri için saf Kotlin fark kontrolü (diff) ve
 * kirli bayrak (dirty flag) tabanlı tembel çizim (lazy rendering) takipçisi.
 *
 * - Görünür olmayan sekmeler veri değişiminde yalnızca kirli işaretlenir;
 *   ilgili sekme açıldığında tek seferde çizilir.
 * - Her bölümün son çizilen anlık durumu `data class` yapısal eşitliğiyle
 *   karşılaştırılır; değişmeyen döngülerde `removeAllViews()` ve yeniden şişirme atlanır.
 * - Gece/Eco görsel durumu değiştiğinde tüm anlık durumlar temizlenir ve
 *   tüm görsel sekmeler kirli işaretlenir; yalnızca aktif sekme hemen yenilenir.
 */
class SectionRenderTracker {

    data class NotificationsSnapshot(
        val connected: Boolean,
        val filterKey: String,
        val homelabItems: List<NotificationItem>,
        val workItems: List<WorkNotificationItem>
    )

    data class TodosSnapshot(
        val connected: Boolean,
        val todos: List<TodoItem>
    )

    data class ServicesSnapshot(
        val services: List<ServiceItem>
    )

    data class ActionsSnapshot(
        val actions: List<ActionItem>,
        val inFlightActionIds: Set<String> = emptySet()
    )

    data class HealthSnapshot(
        val connected: Boolean,
        val host: HostMetrics?,
        val runningServices: Int,
        val totalServices: Int,
        val anyServiceDown: Boolean
    )

    data class DayStripSnapshot(
        val dayKey: String,
        val minutes: Int,
        val city: String,
        val temperature: String,
        val sunriseMinutes: Int,
        val sunsetMinutes: Int,
        val rainByHour: List<Int>,
        val tasks: List<DayStripMath.Task>
    )

    data class RainNoteSnapshot(
        val rainHour: Int?
    )

    private val dirtyTabs = mutableSetOf(
        ScreenMode.MAGIC_MIRROR,
        ScreenMode.INFO_PANEL,
        ScreenMode.DASHBOARD
    )

    private var lastVisualNightOrEco: Boolean? = null

    private var lastNotifications: NotificationsSnapshot? = null
    private var lastTodos: TodosSnapshot? = null
    private var lastServices: ServicesSnapshot? = null
    private var lastActions: ActionsSnapshot? = null
    private var lastHealth: HealthSnapshot? = null
    private var lastDayStrip: DayStripSnapshot? = null
    private var lastRainNote: RainNoteSnapshot? = null

    fun isTabDirty(mode: ScreenMode): Boolean = mode in dirtyTabs

    fun markTabDirty(mode: ScreenMode) {
        if (mode in MANAGED_TABS) {
            dirtyTabs.add(mode)
        }
    }

    fun markAllTabsDirty() {
        dirtyTabs.addAll(MANAGED_TABS)
    }

    /**
     * Veri güncellendiğinde etkilenen tüm sekmeleri kirli işaretler.
     * Yalnızca [currentMode] etkilenen sekmeler içindeyse onun kirli bayrağını
     * temizler ve hemen çizilmesi için `true` döner.
     */
    fun onDataUpdated(
        currentMode: ScreenMode,
        affectedTabs: Set<ScreenMode> = MANAGED_TABS
    ): Boolean {
        for (tab in affectedTabs) {
            if (tab in MANAGED_TABS) {
                dirtyTabs.add(tab)
            }
        }
        return if (currentMode in affectedTabs && currentMode in MANAGED_TABS) {
            dirtyTabs.remove(currentMode)
            true
        } else {
            false
        }
    }

    /**
     * Kullanıcı yeni bir sekmeye geçtiğinde çağrılır.
     * Sekme kirliyse bayrağı temizler ve hemen çizilmesi gerektiğini bildirir (`true`).
     */
    fun onTabSelected(mode: ScreenMode): Boolean = dirtyTabs.remove(mode)

    /**
     * Gece modu veya Eco Kehribar görsel durumu değiştiğinde tüm bölüm anlık
     * kayıtlarını geçersiz kılar, tüm yönetilen sekmeleri kirli işaretler ve
     * yalnızca aktif sekme yönetilen bir sekmeyse hemen yenilenmesi için `true` döner.
     * Görsel durum değişmediyse hiçbir anlık kayıt silinmez ve `false` döner.
     */
    fun onVisualStateChanged(nightOrEcoActive: Boolean, currentMode: ScreenMode): Boolean {
        if (lastVisualNightOrEco == nightOrEcoActive) return false
        lastVisualNightOrEco = nightOrEcoActive
        invalidateAllSnapshots()
        markAllTabsDirty()
        return if (currentMode in MANAGED_TABS) {
            dirtyTabs.remove(currentMode)
            true
        } else {
            false
        }
    }

    fun invalidateAllSnapshots() {
        lastNotifications = null
        lastTodos = null
        lastServices = null
        lastActions = null
        lastHealth = null
        lastDayStrip = null
        lastRainNote = null
    }

    fun shouldRenderNotifications(snapshot: NotificationsSnapshot): Boolean {
        if (snapshot == lastNotifications) return false
        lastNotifications = snapshot
        return true
    }

    fun shouldRenderTodos(snapshot: TodosSnapshot): Boolean {
        if (snapshot == lastTodos) return false
        lastTodos = snapshot
        return true
    }

    fun shouldRenderServices(snapshot: ServicesSnapshot): Boolean {
        if (snapshot == lastServices) return false
        lastServices = snapshot
        return true
    }

    fun shouldRenderActions(snapshot: ActionsSnapshot): Boolean {
        if (snapshot == lastActions) return false
        lastActions = snapshot
        return true
    }

    fun shouldRenderHealth(snapshot: HealthSnapshot): Boolean {
        if (snapshot == lastHealth) return false
        lastHealth = snapshot
        return true
    }

    fun shouldRenderDayStrip(snapshot: DayStripSnapshot): Boolean {
        if (snapshot == lastDayStrip) return false
        lastDayStrip = snapshot
        return true
    }

    fun shouldRenderRainNote(snapshot: RainNoteSnapshot): Boolean {
        if (snapshot == lastRainNote) return false
        lastRainNote = snapshot
        return true
    }

    companion object {
        val MANAGED_TABS: Set<ScreenMode> = setOf(
            ScreenMode.MAGIC_MIRROR,
            ScreenMode.INFO_PANEL,
            ScreenMode.DASHBOARD
        )
    }
}
