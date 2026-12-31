package com.vision.kiosk.ui

import com.vision.kiosk.model.ActionItem
import com.vision.kiosk.model.HostMetrics
import com.vision.kiosk.model.NotificationItem
import com.vision.kiosk.model.ScreenMode
import com.vision.kiosk.model.ServiceItem
import com.vision.kiosk.model.TodoItem
import com.vision.kiosk.model.WorkNotificationItem
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SectionRenderTrackerTest {

    private fun sampleHost(cpu: Double = 22.5) = HostMetrics(
        cpuPercent = cpu,
        ramUsedMb = 2048,
        ramTotalMb = 8192,
        tempC = 48.0,
        diskUsedPercent = 41.0,
        uptimeHours = 36
    )

    private fun sampleNotif(id: String = "n1", title: String = "Backup ok") = NotificationItem(
        id = id,
        source = "homelab",
        title = title,
        body = "Completed",
        timestamp = "2026-12-31T10:00:00Z",
        priority = "normal"
    )

    private fun sampleWorkNotif(id: String = "w1") = WorkNotificationItem(
        id = id,
        deviceId = "pc1",
        deviceName = "Desktop",
        app = "Teams",
        title = "Standup",
        body = "Starting soon",
        timestamp = "2026-12-31T10:05:00Z",
        focusButtonId = "btn_teams"
    )

    private fun sampleTodo(id: String = "t1", done: Boolean = false) = TodoItem(
        id = id,
        title = "Check NAS",
        done = done,
        dueTime = "14:00",
        category = "Ops"
    )

    private fun sampleService(name: String = "Jellyfin", status: String = "running") = ServiceItem(
        name = name,
        status = status,
        url = "http://192.168.1.10:8096"
    )

    private fun sampleAction(id: String = "reboot") = ActionItem(
        id = id,
        label = "Restart Docker",
        category = "system",
        confirmRequired = true
    )

    @Test
    fun identicalSnapshots_skipRerenderForAllSections() {
        val tracker = SectionRenderTracker()

        val notifSnap = SectionRenderTracker.NotificationsSnapshot(
            connected = true,
            filterKey = "ALL",
            homelabItems = listOf(sampleNotif()),
            workItems = listOf(sampleWorkNotif())
        )
        assertTrue(tracker.shouldRenderNotifications(notifSnap))
        assertFalse(tracker.shouldRenderNotifications(notifSnap.copy()))

        val todoSnap = SectionRenderTracker.TodosSnapshot(
            connected = true,
            todos = listOf(sampleTodo())
        )
        assertTrue(tracker.shouldRenderTodos(todoSnap))
        assertFalse(tracker.shouldRenderTodos(todoSnap.copy()))

        val servicesSnap = SectionRenderTracker.ServicesSnapshot(listOf(sampleService()))
        assertTrue(tracker.shouldRenderServices(servicesSnap))
        assertFalse(tracker.shouldRenderServices(servicesSnap.copy()))

        val actionsSnap = SectionRenderTracker.ActionsSnapshot(listOf(sampleAction()))
        assertTrue(tracker.shouldRenderActions(actionsSnap))
        assertFalse(tracker.shouldRenderActions(actionsSnap.copy()))

        val healthSnap = SectionRenderTracker.HealthSnapshot(
            connected = true,
            host = sampleHost(),
            runningServices = 1,
            totalServices = 1,
            anyServiceDown = false
        )
        assertTrue(tracker.shouldRenderHealth(healthSnap))
        assertFalse(tracker.shouldRenderHealth(healthSnap.copy()))

        val dayStripSnap = SectionRenderTracker.DayStripSnapshot(
            dayKey = "2026-365",
            minutes = 600,
            city = "Ankara",
            temperature = "12°",
            sunriseMinutes = 450,
            sunsetMinutes = 1050,
            rainByHour = List(24) { 0 },
            tasks = listOf(DayStripMath.Task(840, "Check NAS", false))
        )
        assertTrue(tracker.shouldRenderDayStrip(dayStripSnap))
        assertFalse(tracker.shouldRenderDayStrip(dayStripSnap.copy()))

        val rainSnap = SectionRenderTracker.RainNoteSnapshot(rainHour = 16)
        assertTrue(tracker.shouldRenderRainNote(rainSnap))
        assertFalse(tracker.shouldRenderRainNote(SectionRenderTracker.RainNoteSnapshot(rainHour = 16)))
    }

    @Test
    fun changedSectionData_triggersOnlyChangedSection() {
        val tracker = SectionRenderTracker()

        val baseNotif = SectionRenderTracker.NotificationsSnapshot(
            connected = true,
            filterKey = "ALL",
            homelabItems = listOf(sampleNotif()),
            workItems = emptyList()
        )
        val baseTodo = SectionRenderTracker.TodosSnapshot(true, listOf(sampleTodo()))
        val baseServices = SectionRenderTracker.ServicesSnapshot(listOf(sampleService()))
        val baseActions = SectionRenderTracker.ActionsSnapshot(listOf(sampleAction()))

        assertTrue(tracker.shouldRenderNotifications(baseNotif))
        assertTrue(tracker.shouldRenderTodos(baseTodo))
        assertTrue(tracker.shouldRenderServices(baseServices))
        assertTrue(tracker.shouldRenderActions(baseActions))

        // Filter change triggers notifications only
        assertTrue(tracker.shouldRenderNotifications(baseNotif.copy(filterKey = "WORK")))
        assertFalse(tracker.shouldRenderTodos(baseTodo))
        assertFalse(tracker.shouldRenderServices(baseServices))
        assertFalse(tracker.shouldRenderActions(baseActions))

        // Todo done toggle triggers todos only
        assertTrue(tracker.shouldRenderTodos(SectionRenderTracker.TodosSnapshot(true, listOf(sampleTodo(done = true)))))
        assertFalse(tracker.shouldRenderServices(baseServices))
        assertFalse(tracker.shouldRenderActions(baseActions))

        // Service status change triggers services only
        assertTrue(tracker.shouldRenderServices(SectionRenderTracker.ServicesSnapshot(listOf(sampleService(status = "down")))))
        assertFalse(tracker.shouldRenderActions(baseActions))
    }

    @Test
    fun hiddenTabs_areMarkedDirtyAndFlushedOnTabSelection() {
        val tracker = SectionRenderTracker()
        // Initial selection clears initial dirty flag for MAGIC_MIRROR
        assertTrue(tracker.onTabSelected(ScreenMode.MAGIC_MIRROR))
        assertFalse(tracker.onTabSelected(ScreenMode.MAGIC_MIRROR))

        // Data arrives while user is on MAGIC_MIRROR -> renders only MAGIC_MIRROR, marks INFO_PANEL and DASHBOARD dirty
        assertTrue(tracker.onDataUpdated(currentMode = ScreenMode.MAGIC_MIRROR))
        assertFalse(tracker.isTabDirty(ScreenMode.MAGIC_MIRROR))
        assertTrue(tracker.isTabDirty(ScreenMode.INFO_PANEL))
        assertTrue(tracker.isTabDirty(ScreenMode.DASHBOARD))

        // Data arrives while user is on AI or PC_MEDIA -> no managed tab renders immediately
        assertFalse(tracker.onDataUpdated(currentMode = ScreenMode.AI))
        assertFalse(tracker.onDataUpdated(currentMode = ScreenMode.PC_MEDIA))
        assertTrue(tracker.isTabDirty(ScreenMode.MAGIC_MIRROR))
        assertTrue(tracker.isTabDirty(ScreenMode.INFO_PANEL))
        assertTrue(tracker.isTabDirty(ScreenMode.DASHBOARD))

        // Switching to INFO_PANEL flushes dirty flag once
        assertTrue(tracker.onTabSelected(ScreenMode.INFO_PANEL))
        assertFalse(tracker.isTabDirty(ScreenMode.INFO_PANEL))
        assertFalse(tracker.onTabSelected(ScreenMode.INFO_PANEL))
        // DASHBOARD remains dirty until visited
        assertTrue(tracker.isTabDirty(ScreenMode.DASHBOARD))
    }

    @Test
    fun visualStateChange_invalidatesAllSnapshotsAndMarksAllTabsDirty() {
        val tracker = SectionRenderTracker()

        // First visual state application (day mode) on INFO_PANEL
        assertTrue(tracker.onVisualStateChanged(nightOrEcoActive = false, currentMode = ScreenMode.INFO_PANEL))
        assertFalse(tracker.isTabDirty(ScreenMode.INFO_PANEL))
        assertTrue(tracker.isTabDirty(ScreenMode.MAGIC_MIRROR))
        assertTrue(tracker.isTabDirty(ScreenMode.DASHBOARD))

        val todosSnap = SectionRenderTracker.TodosSnapshot(true, listOf(sampleTodo()))
        val servicesSnap = SectionRenderTracker.ServicesSnapshot(listOf(sampleService()))
        assertTrue(tracker.shouldRenderTodos(todosSnap))
        assertTrue(tracker.shouldRenderServices(servicesSnap))
        assertFalse(tracker.shouldRenderTodos(todosSnap))
        assertFalse(tracker.shouldRenderServices(servicesSnap))

        // Repeated call with same visual state does NOT invalidate snapshots
        assertFalse(tracker.onVisualStateChanged(nightOrEcoActive = false, currentMode = ScreenMode.INFO_PANEL))
        assertFalse(tracker.shouldRenderTodos(todosSnap))
        assertFalse(tracker.shouldRenderServices(servicesSnap))

        // Switching to Night/Eco mode invalidates all snapshots and marks hidden tabs dirty
        assertTrue(tracker.onVisualStateChanged(nightOrEcoActive = true, currentMode = ScreenMode.INFO_PANEL))
        assertFalse(tracker.isTabDirty(ScreenMode.INFO_PANEL))
        assertTrue(tracker.isTabDirty(ScreenMode.MAGIC_MIRROR))
        assertTrue(tracker.isTabDirty(ScreenMode.DASHBOARD))

        // Snapshots must now re-render with updated colors
        assertTrue(tracker.shouldRenderTodos(todosSnap))
        assertTrue(tracker.shouldRenderServices(servicesSnap))

        // If visual state changes while on APPS (non-managed tab), all 3 managed tabs stay dirty and returns false
        assertFalse(tracker.onVisualStateChanged(nightOrEcoActive = false, currentMode = ScreenMode.APPS))
        assertTrue(tracker.isTabDirty(ScreenMode.MAGIC_MIRROR))
        assertTrue(tracker.isTabDirty(ScreenMode.INFO_PANEL))
        assertTrue(tracker.isTabDirty(ScreenMode.DASHBOARD))
    }
}
