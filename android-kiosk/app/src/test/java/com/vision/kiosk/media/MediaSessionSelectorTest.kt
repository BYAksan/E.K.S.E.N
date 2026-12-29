package com.vision.kiosk.media

import com.vision.kiosk.model.MediaKind
import com.vision.kiosk.model.MediaPlaybackStatus
import com.vision.kiosk.model.MediaState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class MediaSessionSelectorTest {

    private var fakeNowMs: Long = 1_000L
    private lateinit var selector: MediaSessionSelector

    @Before
    fun setUp() {
        selector = MediaSessionSelector(nowMs = { fakeNowMs })
    }

    private fun state(
        status: MediaPlaybackStatus,
        title: String = "Track",
        artHash: String = "",
        artBase64: String? = null
    ) = MediaState(
        status = status,
        mediaKind = MediaKind.MUSIC,
        aspect = "1:1",
        app = "Spotify",
        title = title,
        artist = "Artist",
        artHash = artHash,
        artBase64 = artBase64
    )

    @Test
    fun emptyAndLifecycleTransitions_singlePc() {
        val initial = selector.snapshot()
        assertNull(initial.activeState)
        assertEquals(0, initial.connectedCount)
        assertNull(selector.activeSessionKey())

        val connected = selector.onConnect("pc-a", "pc-a", "Laptop")
        assertNull(connected.activeState)
        assertEquals(1, connected.connectedCount)

        val playing = selector.onState("pc-a", state(MediaPlaybackStatus.PLAYING, title = "Song 1"))
        assertEquals("Song 1", playing.activeState?.title)
        assertEquals("Laptop", playing.activeState?.deviceName)
        assertEquals("pc-a", selector.activeSessionKey())

        val paused = selector.onState("pc-a", state(MediaPlaybackStatus.PAUSED, title = "Song 1"))
        assertEquals(MediaPlaybackStatus.PAUSED, paused.activeState?.status)

        val stopped = selector.onState("pc-a", state(MediaPlaybackStatus.STOPPED, title = ""))
        assertNull(stopped.activeState)
        assertEquals(1, stopped.connectedCount)
        assertNull(selector.activeSessionKey())
    }

    @Test
    fun multiPc_lastPlayingWinsAndFallback() {
        selector.onConnect("pc-a", "pc-a", "PC-A")
        selector.onConnect("pc-b", "pc-b", "PC-B")

        fakeNowMs = 100L
        selector.onState("pc-a", state(MediaPlaybackStatus.PLAYING, title = "A Playing"))
        fakeNowMs = 200L
        val snap1 = selector.onState("pc-b", state(MediaPlaybackStatus.PAUSED, title = "B Paused"))
        // PLAYING > PAUSED (daha eski timestamp olsa bile)
        assertEquals("A Playing", snap1.activeState?.title)
        assertEquals("pc-a", selector.activeSessionKey())

        // PC-B playing'e geçerse en güncel PLAYING kazanır
        fakeNowMs = 300L
        val snap2 = selector.onState("pc-b", state(MediaPlaybackStatus.PLAYING, title = "B Playing"))
        assertEquals("B Playing", snap2.activeState?.title)
        assertEquals("pc-b", selector.activeSessionKey())

        // Aynı timestamp'te sonraki gelen güncelleme kazanır (monotonic seq)
        val snap3 = selector.onState("pc-a", state(MediaPlaybackStatus.PLAYING, title = "A EqualTs"))
        assertEquals("A EqualTs", snap3.activeState?.title)
        assertEquals("pc-a", selector.activeSessionKey())

        // PC-A STOPPED olursa, PC-B halen PLAYING olduğu için PC-B kazanır
        fakeNowMs = 400L
        val snap4 = selector.onState("pc-a", state(MediaPlaybackStatus.STOPPED, title = ""))
        assertEquals("B Playing", snap4.activeState?.title)
        assertEquals("pc-b", selector.activeSessionKey())

        // PC-B PAUSED'a geçer, sonra PC-B koparsa boş görünüm olur (PC-A STOPPED)
        selector.onState("pc-b", state(MediaPlaybackStatus.PAUSED, title = "B Paused"))
        val snap5 = selector.onDisconnect("pc-b")
        assertNull(snap5.activeState)
        assertEquals(1, snap5.connectedCount)
    }

    @Test
    fun deltaArtworkRetentionAcrossPcSwitchAndArtClear() {
        selector.onConnect("pc-a", "pc-a", "PC-A")
        selector.onConnect("pc-b", "pc-b", "PC-B")

        fakeNowMs = 100L
        selector.onState("pc-a", state(MediaPlaybackStatus.PLAYING, title = "A", artHash = "h1", artBase64 = "art-a"))

        fakeNowMs = 200L
        val bWins = selector.onState("pc-b", state(MediaPlaybackStatus.PLAYING, title = "B", artHash = "h2", artBase64 = "art-b"))
        assertEquals("art-b", bWins.activeState?.artBase64)

        // PC-B durur, PC-A aynı art_hash ile art_b64 göndermeden tekrar aktif olur -> art-a korunmalı
        fakeNowMs = 300L
        selector.onState("pc-b", state(MediaPlaybackStatus.STOPPED))
        fakeNowMs = 400L
        val aReturns = selector.onState("pc-a", state(MediaPlaybackStatus.PLAYING, title = "A", artHash = "h1", artBase64 = null))
        assertEquals("art-a", aReturns.activeState?.artBase64)

        // PC-A kapaksız parçaya geçerse (art_hash == "") -> artBase64 null olur
        fakeNowMs = 500L
        val cleared = selector.onState("pc-a", state(MediaPlaybackStatus.PLAYING, title = "NoArt", artHash = "", artBase64 = null))
        assertNull(cleared.activeState?.artBase64)
    }
}
