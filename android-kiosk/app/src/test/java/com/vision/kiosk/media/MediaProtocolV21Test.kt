package com.vision.kiosk.media

import com.vision.kiosk.model.MediaKind
import com.vision.kiosk.model.MediaPlaybackStatus
import com.vision.kiosk.model.MediaState
import com.vision.kiosk.model.PcPresence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaProtocolV21Test {

    @Test
    fun roundtrip_presence() {
        val presence = MediaProtocol.MediaMessage.PresenceMessage(
            PcPresence(inMeeting = true, micActive = true, app = "Teams")
        )
        val encodedPresence = MediaProtocol.serialize(presence)
        assertEquals(presence, (MediaProtocol.parseLine(encodedPresence) as MediaProtocol.ParseResult.Ok).message)

        // Exact pc-agent JSON
        val rawPresence = """{"type":"presence","in_meeting":true,"mic_active":false,"app":"Zoom"}"""
        val parsedP = (MediaProtocol.parseLine(rawPresence) as MediaProtocol.ParseResult.Ok).message
            as MediaProtocol.MediaMessage.PresenceMessage
        assertTrue(parsedP.presence.inMeeting)
        assertFalse(parsedP.presence.micActive)
        assertEquals("Zoom", parsedP.presence.app)
    }

    @Test
    fun roundtrip_stateProgressAndSeekCommand() {
        val stateMsg = MediaProtocol.MediaMessage.StateUpdate(
            MediaState(
                status = MediaPlaybackStatus.PLAYING,
                mediaKind = MediaKind.MUSIC,
                aspect = "1:1",
                app = "Spotify",
                title = "Track",
                artist = "Artist",
                artHash = "",
                positionMs = 42_000L,
                durationMs = 210_000L
            )
        )
        val encoded = MediaProtocol.serialize(stateMsg)
        assertTrue(encoded.contains(""""position_ms":42000"""))
        assertTrue(encoded.contains(""""duration_ms":210000"""))
        assertEquals(stateMsg, (MediaProtocol.parseLine(encoded) as MediaProtocol.ParseResult.Ok).message)

        // Backwards compatible: missing position_ms/duration_ms defaults to 0
        val legacy = """{"type":"state","status":"playing","media_kind":"music","aspect":"1:1","app":"Sp","title":"T","artist":"A","art_hash":""}"""
        val parsedLegacy = (MediaProtocol.parseLine(legacy) as MediaProtocol.ParseResult.Ok).message
            as MediaProtocol.MediaMessage.StateUpdate
        assertEquals(0L, parsedLegacy.state.positionMs)
        assertEquals(0L, parsedLegacy.state.durationMs)

        // Seek command roundtrip and negative clamp
        val seekLine = MediaProtocol.encodeSeek(90_000L)
        assertEquals(
            MediaProtocol.MediaMessage.SeekCommandMessage(90_000L),
            (MediaProtocol.parseLine(seekLine) as MediaProtocol.ParseResult.Ok).message
        )
        val negSeek = """{"type":"cmd","action":"seek","position_ms":-500}"""
        assertEquals(
            MediaProtocol.MediaMessage.SeekCommandMessage(0L),
            (MediaProtocol.parseLine(negSeek) as MediaProtocol.ParseResult.Ok).message
        )
    }

    @Test
    fun rejectsMalformedV21Frames() {
        val bad = listOf(
            """{"type":"presence","in_meeting":"yes"}""",
            """{"type":"presence"}""",
            """{"type":"cmd","action":"seek"}""",
            """{"type":"cmd","action":"seek","position_ms":"abc"}"""
        )
        for (raw in bad) {
            val res = MediaProtocol.parseLine(raw)
            assertTrue("Expected error for $raw, got $res", res is MediaProtocol.ParseResult.Error)
        }
    }
}
