package com.vision.kiosk.ui

import com.vision.kiosk.data.AppShortcutsRegistry
import com.vision.kiosk.model.ActionItem
import com.vision.kiosk.model.AppShortcut
import com.vision.kiosk.model.NotificationItem
import com.vision.kiosk.model.WorkNotificationItem
import com.vision.kiosk.ui.controllers.AppsTabController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class NotificationExpandAndActionsTest {

    companion object {
        private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
    }

    private fun resDir(): File {
        val candidates = listOf(File("src/main/res"), File("app/src/main/res"))
        return candidates.firstOrNull { it.isDirectory }
            ?: error("Android res directory not found from ${File(".").absolutePath}")
    }

    private fun parseXml(relativePath: String): Element {
        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        return factory.newDocumentBuilder().parse(File(resDir(), relativePath)).documentElement
    }

    private fun allElements(root: Element): List<Element> {
        val out = mutableListOf<Element>()
        fun visit(el: Element) {
            out.add(el)
            val children = el.childNodes
            for (i in 0 until children.length) {
                val n = children.item(i)
                if (n is Element) visit(n)
            }
        }
        visit(root)
        return out
    }

    private fun viewId(el: Element): String =
        el.getAttributeNS(ANDROID_NS, "id").removePrefix("@+id/").removePrefix("@id/")

    // ---------- NotificationExpandState ----------

    @Test
    fun homelabNotification_togglesExpandAndCollapseBetweenOneAndUnlimitedLines() {
        val state = NotificationExpandState()
        val item = NotificationItem(
            id = "n1",
            source = "proxmox",
            title = "Very long homelab notification title",
            body = "Detailed diagnostic message that gets truncated on a single line",
            timestamp = "2026-12-31T10:00:00Z"
        )
        val key = NotificationExpandState.homelabKey(item)

        assertFalse(state.isExpanded(key))
        assertEquals(1, NotificationExpandState.maxLinesFor(state.isExpanded(key)))

        assertTrue(state.toggle(key))
        assertTrue(state.isExpanded(key))
        assertEquals(Int.MAX_VALUE, NotificationExpandState.maxLinesFor(state.isExpanded(key)))

        assertFalse(state.toggle(key))
        assertFalse(state.isExpanded(key))
        assertEquals(1, NotificationExpandState.maxLinesFor(state.isExpanded(key)))
    }

    @Test
    fun workNotification_keysAreIsolatedAndRespectHideWorkNotificationText() {
        val state = NotificationExpandState()
        val homelab = NotificationItem("same-id", "nas", "Title", "Body", "2026-12-31T10:00:00Z")
        val work = WorkNotificationItem(
            id = "same-id",
            deviceId = "pc-1",
            deviceName = "Work Laptop",
            app = "Teams",
            title = "Alice",
            body = "Can we sync on the release?",
            timestamp = "2026-12-31T10:05:00Z",
            focusButtonId = "btn_teams"
        )

        val workKey = NotificationExpandState.workKey(work)
        val homelabKey = NotificationExpandState.homelabKey(homelab)

        assertTrue(state.toggle(workKey))
        assertTrue(state.isExpanded(workKey))
        assertFalse(state.isExpanded(homelabKey))

        // hideWorkNotificationText=true must keep work body hidden even when expanded
        assertFalse(NotificationExpandState.shouldShowWorkBody(work.body, hideWorkNotificationText = true))
        assertTrue(NotificationExpandState.shouldShowWorkBody(work.body, hideWorkNotificationText = false))
        assertFalse(NotificationExpandState.shouldShowWorkBody("   ", hideWorkNotificationText = false))
    }

    @Test
    fun expandedState_persistsAcrossNotificationsSnapshotRefreshes() {
        val expandState = NotificationExpandState()
        val tracker = SectionRenderTracker()
        val n1 = NotificationItem("n1", "nas", "Disk warning", "Pool at 85%", "2026-12-31T10:00:00Z")
        val n2 = NotificationItem("n2", "docker", "Container restarted", "Jellyfin restarted", "2026-12-31T10:01:00Z")

        val snap1 = SectionRenderTracker.NotificationsSnapshot(
            connected = true,
            filterKey = "ALL/true/false",
            homelabItems = listOf(n1),
            workItems = emptyList()
        )
        assertTrue(tracker.shouldRenderNotifications(snap1))

        val key1 = NotificationExpandState.homelabKey(n1)
        assertTrue(expandState.toggle(key1))

        // New notification arrives -> snapshot changes -> re-render happens, n1 stays expanded
        val snap2 = snap1.copy(homelabItems = listOf(n1, n2))
        assertTrue(tracker.shouldRenderNotifications(snap2))
        assertTrue(expandState.isExpanded(key1))
        assertFalse(expandState.isExpanded(NotificationExpandState.homelabKey(n2)))
    }

    // ---------- SectionRenderTracker ActionsSnapshot in-flight lock ----------

    @Test
    fun actionsSnapshot_rerendersWhenInFlightActionIdsChange() {
        val tracker = SectionRenderTracker()
        val actions = listOf(
            ActionItem("restart_docker", "Restart Docker", "system", confirmRequired = true)
        )

        val idle = SectionRenderTracker.ActionsSnapshot(actions, emptySet())
        val running = SectionRenderTracker.ActionsSnapshot(actions, setOf("restart_docker"))

        assertTrue(tracker.shouldRenderActions(idle))
        assertFalse(tracker.shouldRenderActions(idle.copy()))
        assertTrue(tracker.shouldRenderActions(running))
        assertFalse(tracker.shouldRenderActions(running.copy()))
        assertTrue(tracker.shouldRenderActions(idle))
    }

    // ---------- AppsTabController custom shortcut visibility rule ----------

    @Test
    fun appsTabController_onlyCustomShortcutsShowDeleteTrigger() {
        val builtInJellyfin = AppShortcut("jellyfin", "Jellyfin", "", "http://host", AppShortcutsRegistry.CATEGORY_VIDEO)
        val builtInYoutube = AppShortcut("youtube", "YouTube", "", "https://youtube.com", AppShortcutsRegistry.CATEGORY_VIDEO)
        val homelabService = AppShortcut("homelab_grafana", "Grafana", "", "http://host:3000", AppShortcutsRegistry.CATEGORY_HOMELAB)
        val customShortcut = AppShortcut("custom_123", "My Tool", "", "https://example.com", AppShortcutsRegistry.CATEGORY_CUSTOM)

        assertFalse(AppsTabController.isCustomShortcut(builtInJellyfin))
        assertFalse(AppsTabController.isCustomShortcut(builtInYoutube))
        assertFalse(AppsTabController.isCustomShortcut(homelabService))
        assertTrue(AppsTabController.isCustomShortcut(customShortcut))
    }

    // ---------- Layout XML structure verification ----------

    @Test
    fun infoPanelNotificationsHeader_usesTwoVerticalRowsWithFullWidth48dpFilterChips() {
        val root = parseXml("layout/layout_info_panel.xml")
        val byId = allElements(root).associateBy { viewId(it) }

        val header = byId["notificationsHeader"] ?: error("notificationsHeader missing")
        assertEquals("vertical", header.getAttributeNS(ANDROID_NS, "orientation"))

        val titleRow = byId["notificationsTitleRow"] ?: error("notificationsTitleRow missing")
        val filterRow = byId["notifFilterRow"] ?: error("notifFilterRow missing")
        assertEquals(header, titleRow.parentNode)
        assertEquals(header, filterRow.parentNode)
        assertEquals("match_parent", filterRow.getAttributeNS(ANDROID_NS, "layout_width"))

        for (badgeId in listOf("notificationsTitle", "notificationsCountBadge", "notificationsCriticalBadge")) {
            assertEquals(titleRow, byId[badgeId]?.parentNode)
        }
        for (chipId in listOf("btnNotifFilterAll", "btnNotifFilterHomelab", "btnNotifFilterWork")) {
            val chip = byId[chipId] ?: error("$chipId missing")
            assertEquals(filterRow, chip.parentNode)
            assertEquals("48dp", chip.getAttributeNS(ANDROID_NS, "layout_height"))
            assertEquals("48dp", chip.getAttributeNS(ANDROID_NS, "minHeight"))
        }
    }

    @Test
    fun itemNotification_isClickableWithSelectableBackgroundAndHas48dpWorkAction() {
        val root = parseXml("layout/item_notification.xml")
        assertEquals("true", root.getAttributeNS(ANDROID_NS, "clickable"))
        assertEquals("true", root.getAttributeNS(ANDROID_NS, "focusable"))
        assertTrue(
            root.getAttributeNS(ANDROID_NS, "background").contains("selectableItemBackground")
        )

        val byId = allElements(root).associateBy { viewId(it) }
        val workAction = byId["notifWorkAction"] ?: error("notifWorkAction missing")
        assertEquals("48dp", workAction.getAttributeNS(ANDROID_NS, "layout_height"))
        assertEquals("48dp", workAction.getAttributeNS(ANDROID_NS, "minHeight"))
        assertEquals("gone", workAction.getAttributeNS(ANDROID_NS, "visibility"))
    }

    @Test
    fun itemMonitorPc_has48dpVisibleRemoveButtonWithAccessibilityDescription() {
        val root = parseXml("layout/item_monitor_pc.xml")
        val byId = allElements(root).associateBy { viewId(it) }
        val removeBtn = byId["monitorRemove"] ?: error("monitorRemove missing")

        assertEquals("ImageButton", removeBtn.tagName)
        assertEquals("48dp", removeBtn.getAttributeNS(ANDROID_NS, "layout_width"))
        assertEquals("48dp", removeBtn.getAttributeNS(ANDROID_NS, "layout_height"))
        assertEquals("gone", removeBtn.getAttributeNS(ANDROID_NS, "visibility"))
        assertTrue(removeBtn.getAttributeNS(ANDROID_NS, "contentDescription").isNotBlank())
    }

    @Test
    fun dashboardOffline_hasRetryProgressAnd48dpBtnRetry() {
        val root = parseXml("layout/layout_dashboard.xml")
        val byId = allElements(root).associateBy { viewId(it) }

        val retryBtn = byId["btnRetry"] ?: error("btnRetry missing")
        assertEquals("48dp", retryBtn.getAttributeNS(ANDROID_NS, "minHeight"))

        val progress = byId["retryProgress"]
        assertNotNull("retryProgress missing", progress)
        assertEquals("gone", progress!!.getAttributeNS(ANDROID_NS, "visibility"))
    }
}
