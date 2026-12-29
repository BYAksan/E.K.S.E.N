package com.vision.kiosk.ui

import com.vision.kiosk.model.MediaKind
import com.vision.kiosk.model.MediaPlaybackStatus
import com.vision.kiosk.model.MediaState
import com.vision.kiosk.ui.MediaDisplayHelper.ArtworkAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaDisplayHelperTest {

    private fun sampleState(
        kind: MediaKind = MediaKind.MUSIC,
        aspect: String = "1:1",
        artHash: String = "abc123",
        artBase64: String? = "/9j/4AAQ"
    ) = MediaState(
        status = MediaPlaybackStatus.PLAYING,
        mediaKind = kind,
        aspect = aspect,
        app = "Spotify",
        title = "Track",
        artist = "Artist",
        artHash = artHash,
        artBase64 = artBase64,
        deviceId = "dev-1",
        deviceName = "Is-PC"
    )

    @Test
    fun isWideAspect_respectsAspectAndFallsBackToKind() {
        assertFalse(MediaDisplayHelper.isWideAspect(sampleState(kind = MediaKind.VIDEO, aspect = "1:1")))
        assertTrue(MediaDisplayHelper.isWideAspect(sampleState(kind = MediaKind.MUSIC, aspect = "16:9")))
        assertTrue(MediaDisplayHelper.isWideAspect(sampleState(kind = MediaKind.VIDEO, aspect = "")))
        assertFalse(MediaDisplayHelper.isWideAspect(sampleState(kind = MediaKind.MUSIC, aspect = "unknown")))
    }

    @Test
    fun formatSourceLabel_handlesAllCombinations() {
        assertEquals("Is-PC · YouTube", MediaDisplayHelper.formatSourceLabel(" Is-PC ", " YouTube "))
        assertEquals("Is-PC", MediaDisplayHelper.formatSourceLabel("Is-PC", ""))
        assertEquals("Spotify", MediaDisplayHelper.formatSourceLabel(" ", "Spotify"))
        assertEquals("PC", MediaDisplayHelper.formatSourceLabel("", "  "))
    }

    @Test
    fun formatEndpoint_handlesNullAndValidIp() {
        assertEquals("192.168.1.42:8765", MediaDisplayHelper.formatEndpoint(" 192.168.1.42 ", 8765))
        assertNull(MediaDisplayHelper.formatEndpoint(null, 8765))
        assertNull(MediaDisplayHelper.formatEndpoint("   ", 8765))
    }

    @Test
    fun decideArtworkAction_deduplicatesAndHandlesNightAndEmptyHash() {
        val state = sampleState(artHash = "h1", artBase64 = "data")
        assertEquals(
            ArtworkAction.HIDE_NIGHT,
            MediaDisplayHelper.decideArtworkAction(state, nightActive = true, renderedArtHash = "h1", hasValidBitmap = true)
        )
        assertEquals(
            ArtworkAction.CLEAR_FALLBACK,
            MediaDisplayHelper.decideArtworkAction(null, nightActive = false, renderedArtHash = "h1", hasValidBitmap = true)
        )
        assertEquals(
            ArtworkAction.CLEAR_FALLBACK,
            MediaDisplayHelper.decideArtworkAction(sampleState(artHash = "", artBase64 = "data"), nightActive = false, renderedArtHash = "h1", hasValidBitmap = true)
        )
        assertEquals(
            ArtworkAction.SHOW_CACHED,
            MediaDisplayHelper.decideArtworkAction(state, nightActive = false, renderedArtHash = "h1", hasValidBitmap = true)
        )
        assertEquals(
            ArtworkAction.DECODE,
            MediaDisplayHelper.decideArtworkAction(state, nightActive = false, renderedArtHash = "h1", hasValidBitmap = false)
        )
        assertEquals(
            ArtworkAction.DECODE,
            MediaDisplayHelper.decideArtworkAction(state, nightActive = false, renderedArtHash = "h0", hasValidBitmap = true)
        )
        assertEquals(
            ArtworkAction.CLEAR_FALLBACK,
            MediaDisplayHelper.decideArtworkAction(sampleState(artHash = "h2", artBase64 = null), nightActive = false, renderedArtHash = "h1", hasValidBitmap = true)
        )
    }

    @Test
    fun calculateInSampleSize_capsDimensionsWithinMaxBounds() {
        assertEquals(1, MediaDisplayHelper.calculateInSampleSize(360, 360, 540, 540))
        assertEquals(1, MediaDisplayHelper.calculateInSampleSize(480, 270, 540, 540))
        assertEquals(1, MediaDisplayHelper.calculateInSampleSize(540, 540, 540, 540))
        assertEquals(2, MediaDisplayHelper.calculateInSampleSize(1080, 1080, 540, 540))
        assertEquals(4, MediaDisplayHelper.calculateInSampleSize(1920, 1080, 540, 540))
        assertEquals(8, MediaDisplayHelper.calculateInSampleSize(4000, 4000, 540, 540))
        assertEquals(1, MediaDisplayHelper.calculateInSampleSize(0, 500, 540, 540))
    }
}
