package com.vision.kiosk.media

import com.vision.kiosk.model.MediaKind
import com.vision.kiosk.model.MediaPlaybackStatus
import com.vision.kiosk.model.MediaState
import com.vision.kiosk.model.WorkNotificationItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class MediaSessionSelectorV2Test {

    private var nowMs = 1_000L
    private lateinit var selector: MediaSessionSelector

    @Before
    fun setUp() {
        selector = MediaSessionSelector(nowMs = { nowMs })
    }

    private fun sampleState(status: MediaPlaybackStatus, title: String) = MediaState(
        status = status,
        mediaKind = MediaKind.MUSIC,
        aspect = "1:1",
        app = "Spotify",
        title = title,
        artist = "Artist",
        artHash = ""
    )

    @Test
    fun tracksWorkNotificationsPerPcAndAggregates() {
        selector.onConnect("win-pc", "win-pc", "İş PC")
        selector.onConnect("lin-pc", "lin-pc", "my-laptop")

        selector.onWorkNotifications(
            "win-pc",
            listOf(
                WorkNotificationItem("wn-1", "", "", "Teams", "Ahmet", "Merhaba", "10:00", "focus_teams"),
                WorkNotificationItem("wn-1", "", "", "Teams", "Ahmet", "Merhaba", "10:00", "focus_teams"),
                WorkNotificationItem("wn-2", "", "", "Outlook", "Rapor", "Yeni mail", "10:05", "focus_mail")
            )
        )

        assertTrue("work_notifications" in selector.getConnectedPc("win-pc")!!.capabilities)

        // Work notifications are enriched with deviceId/deviceName and deduplicated
        val allNotifs = selector.getAllWorkNotifications()
        assertEquals(2, allNotifs.size)
        assertEquals("win-pc", allNotifs[0].deviceId)
        assertEquals("İş PC", allNotifs[0].deviceName)
        assertEquals("wn-2", allNotifs[1].id)

        // Disconnecting win-pc clears its notifications
        selector.onDisconnect("win-pc")
        assertTrue(selector.getAllWorkNotifications().isEmpty())
        assertEquals(1, selector.getConnectedPcs().size)
    }

    @Test
    fun manualSelectPc_overridesLastPlayingWinsAndFallsBackWhenDisconnected() {
        selector.onConnect("pc-a", "pc-a", "PC-A")
        selector.onConnect("pc-b", "pc-b", "PC-B")

        nowMs = 100L
        selector.onState("pc-a", sampleState(MediaPlaybackStatus.PAUSED, "Song A"))
        nowMs = 200L
        selector.onState("pc-b", sampleState(MediaPlaybackStatus.PLAYING, "Song B"))

        // Auto mode -> PC-B wins
        assertEquals("pc-b", selector.activeSessionKey())
        assertEquals("Song B", selector.snapshot().activeState?.title)

        // Manual select PC-A -> shows PC-A even though PC-B is PLAYING
        val snapA = selector.selectPc("pc-a")
        assertEquals("pc-a", selector.activeSessionKey())
        assertEquals("pc-a", selector.getSelectedDeviceId())
        assertEquals("Song A", snapA.activeState?.title)

        // Disconnect PC-A -> falls back to PC-B cleanly
        val snapAfterDrop = selector.onDisconnect("pc-a")
        assertEquals("pc-b", selector.activeSessionKey())
        assertEquals("Song B", snapAfterDrop.activeState?.title)

        // Manual select PC-B while stopped -> activeState is null
        nowMs = 300L
        selector.selectPc("pc-b")
        val snapStopped = selector.onState("pc-b", sampleState(MediaPlaybackStatus.STOPPED, ""))
        assertNull(snapStopped.activeState)
        assertEquals("pc-b", selector.getSelectedDeviceId())

        // Clearing manual selection restores auto mode
        selector.selectPc(null)
        assertNull(selector.getManualSelectedDeviceId())
    }

    @Test
    fun tracksMeetingPresence() {
        selector.onConnect("win-pc", "win-pc", "İş PC")
        assertEquals(false, selector.hasAnyMeeting())
        selector.onPresence("win-pc", com.vision.kiosk.model.PcPresence(inMeeting = true, micActive = true, app = "Teams"))
        assertTrue(selector.hasAnyMeeting())
        assertEquals("Teams", selector.getActiveMeetingApp())
        assertTrue("presence" in selector.getConnectedPc("win-pc")!!.capabilities)

        selector.onDisconnect("win-pc")
        assertEquals(false, selector.hasAnyMeeting())
        assertEquals("", selector.getActiveMeetingApp())
    }
}
