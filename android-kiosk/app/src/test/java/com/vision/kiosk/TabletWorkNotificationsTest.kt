package com.vision.kiosk

import android.app.Notification
import com.vision.kiosk.util.TabletWorkNotifications.appFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TabletWorkNotificationsTest {
    @Test
    fun `only Teams and Outlook are listed`() {
        assertEquals("Teams", appFor("com.microsoft.teams", 0))
        assertEquals("Outlook", appFor("com.microsoft.office.outlook", 0))
        assertNull(appFor("com.google.android.gm", 0))
        assertNull(appFor("com.anthropic.claude", 0))
    }

    @Test
    fun `group summaries and ongoing notifications are skipped`() {
        assertNull(appFor("com.microsoft.teams", Notification.FLAG_ONGOING_EVENT))
        assertNull(appFor("com.microsoft.office.outlook", Notification.FLAG_GROUP_SUMMARY))
        assertEquals("Outlook", appFor("com.microsoft.office.outlook", Notification.FLAG_AUTO_CANCEL))
    }
}
