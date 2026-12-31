package com.vision.kiosk.media

import com.vision.kiosk.data.VisionPrefs
import com.vision.kiosk.model.MediaCommand
import com.vision.kiosk.model.MediaKind
import com.vision.kiosk.model.MediaPlaybackStatus
import com.vision.kiosk.model.MediaState
import com.vision.kiosk.model.ScreenMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaProtocolTest {

    @Test
    fun roundtrip_allEightMessageTypes() {
        val messages = listOf(
            MediaProtocol.MediaMessage.PairRequest("482917", "dev-1", "Is-PC"),
            MediaProtocol.MediaMessage.PairedResponse("a".repeat(64)),
            MediaProtocol.MediaMessage.AuthChallenge("dev-1", "1".repeat(32)),
            MediaProtocol.MediaMessage.AuthChallengeResp("1".repeat(32), "2".repeat(32)),
            MediaProtocol.MediaMessage.AuthRequest("dev-1", "Is-PC", proof = "c".repeat(64), supportsRoles = true),
            MediaProtocol.MediaMessage.AuthOk("1".repeat(32), "2".repeat(32), "d".repeat(64)),
            MediaProtocol.MediaMessage.StateUpdate(
                MediaState(
                    status = MediaPlaybackStatus.PLAYING,
                    mediaKind = MediaKind.VIDEO,
                    aspect = "16:9",
                    app = "YouTube",
                    title = "Büyük Türkçe Başlık 🎵",
                    artist = "Kanal Adı",
                    artHash = "deadbeef",
                    artBase64 = "AQIDBA=="
                )
            ),
            MediaProtocol.MediaMessage.CommandMessage(MediaCommand.PLAY_PAUSE),
            MediaProtocol.MediaMessage.CommandMessage(MediaCommand.NEXT),
            MediaProtocol.MediaMessage.CommandMessage(MediaCommand.PREVIOUS),
            MediaProtocol.MediaMessage.Ping,
            MediaProtocol.MediaMessage.Pong,
            MediaProtocol.MediaMessage.ErrorMessage(MediaProtocol.ERR_UNAUTHORIZED)
        )

        for (msg in messages) {
            val encoded = MediaProtocol.serialize(msg)
            assertFalse("Serialized line must not contain LF", encoded.contains('\n'))
            assertFalse("Serialized line must not contain CR", encoded.contains('\r'))
            val parsed = MediaProtocol.parseLine(encoded)
            assertTrue("Expected Ok for $encoded, got $parsed", parsed is MediaProtocol.ParseResult.Ok)
            assertEquals(msg, (parsed as MediaProtocol.ParseResult.Ok).message)
        }
    }

    @Test
    fun serialize_escapesNewlinesAndSpecialCharsSingleLine() {
        val msg = MediaProtocol.MediaMessage.StateUpdate(
            MediaState(
                status = MediaPlaybackStatus.PAUSED,
                mediaKind = MediaKind.MUSIC,
                aspect = "1:1",
                app = "Spotify",
                title = "Line1\nLine2\r\n\"Quoted\"\\Slash",
                artist = "Şarkıcı 🎧",
                artHash = "hash1",
                artBase64 = null
            )
        )
        val line = MediaProtocol.serialize(msg)
        assertFalse(line.contains('\n'))
        assertFalse(line.contains('\r'))
        assertFalse(line.contains("art_b64"))

        val parsed = MediaProtocol.parseLine(line) as MediaProtocol.ParseResult.Ok
        val state = (parsed.message as MediaProtocol.MediaMessage.StateUpdate).state
        assertEquals("Line1\nLine2\r\n\"Quoted\"\\Slash", state.title)
        assertNull(state.artBase64)
    }

    @Test
    fun parseState_guardsJsonNullTrapAndDefaultsAspect() {
        val json = """
            {"type":"state","status":"playing","media_kind":"video","app":null,"title":null,"artist":null,"art_hash":"","art_b64":null}
        """.trim()
        val res = MediaProtocol.parseLine(json) as MediaProtocol.ParseResult.Ok
        val st = (res.message as MediaProtocol.MediaMessage.StateUpdate).state
        assertEquals("16:9", st.aspect)
        assertEquals("", st.app)
        assertEquals("", st.title)
        assertEquals("", st.artist)
        assertNull(st.artBase64)

        val musicNoArt = """
            {"type":"state","status":"paused","media_kind":"music","art_hash":"","art_b64":""}
        """.trim()
        val res2 = MediaProtocol.parseLine(musicNoArt) as MediaProtocol.ParseResult.Ok
        val st2 = (res2.message as MediaProtocol.MediaMessage.StateUpdate).state
        assertEquals("1:1", st2.aspect)
        assertNull(st2.artBase64)
    }

    @Test
    fun parseLine_enforcesUtf8ByteCapWithMultibyteCharacters() {
        // 'ğ' UTF-8'de 2 byte'tır; String.length < MAX_LINE_BYTES olsa bile byte sınırı aşılabilir.
        val prefix = """{"type":"state","status":"playing","media_kind":"music","aspect":"1:1","app":"Sp","title":""""
        val suffix = """","artist":"A","art_hash":""}"""
        val overhead = prefix.toByteArray(Charsets.UTF_8).size + suffix.toByteArray(Charsets.UTF_8).size

        val exactRemaining = MediaProtocol.MAX_LINE_BYTES - overhead
        val exactTitle = "a".repeat(exactRemaining)
        val okResult = MediaProtocol.parseLine(prefix + exactTitle + suffix)
        assertTrue(okResult is MediaProtocol.ParseResult.Ok)

        // Şimdi (exactRemaining / 2) + 1 adet 'ğ' koyarak karakter sayısını küçük tut, byte sayısını > MAX_LINE_BYTES yap
        val charCount = (exactRemaining / 2) + 1
        assertTrue(prefix.length + charCount + suffix.length < MediaProtocol.MAX_LINE_BYTES)
        val overByteLine = prefix + "ğ".repeat(charCount) + suffix
        assertTrue(overByteLine.toByteArray(Charsets.UTF_8).size > MediaProtocol.MAX_LINE_BYTES)

        val err = MediaProtocol.parseLine(overByteLine) as MediaProtocol.ParseResult.Error
        assertEquals(MediaProtocol.ERR_BAD_REQUEST, err.reason)
        assertTrue(err.shouldCloseConnection)
    }

    @Test
    fun parseState_enforcesMaxArtB64Bytes() {
        val exactArt = "A".repeat(MediaProtocol.MAX_ART_B64_BYTES)
        val prefix = """{"type":"state","status":"playing","media_kind":"music","aspect":"1:1","app":"Sp","title":"T","artist":"A","art_hash":"h1","art_b64":""""
        val suffix = """"}"""
        // MAX_ART_B64_BYTES (96 KB) + prefix/suffix < MAX_LINE_BYTES (128 KB)
        val okRes = MediaProtocol.parseLine(prefix + exactArt + suffix)
        assertTrue(okRes is MediaProtocol.ParseResult.Ok)

        val overArt = "A".repeat(MediaProtocol.MAX_ART_B64_BYTES + 1)
        val errRes = MediaProtocol.parseLine(prefix + overArt + suffix) as MediaProtocol.ParseResult.Error
        assertEquals(MediaProtocol.ERR_BAD_REQUEST, errRes.reason)
        assertTrue(errRes.shouldCloseConnection)
    }

    @Test
    fun parseLine_rejectsMalformedInputsAndWrongFieldTypes() {
        val badInputs = listOf(
            "",
            "   ",
            "{not json",
            "[1,2,3]",
            """{"type":"unknown"}""",
            """{"type":"pair","pin":123456,"device_id":"d1"}""",
            """{"type":"pair","pin":"123456","device_id":""}""",
            """{"type":"auth","device_id":"d1"}""",
            """{"type":"state","status":"buffering","media_kind":"music"}""",
            """{"type":"state","status":"playing","media_kind":"podcast"}""",
            """{"type":"state","status":"playing","media_kind":"music","aspect":"4:3"}""",
            """{"type":"state","status":"playing","media_kind":"music","art_b64":123}""",
            """{"type":"cmd","action":"seek"}""",
            "{\"type\":\"ping\"}\n{\"type\":\"pong\"}"
        )

        for (raw in badInputs) {
            val res = MediaProtocol.parseLine(raw)
            assertTrue("Expected error for: $raw", res is MediaProtocol.ParseResult.Error)
        }
    }

    @Test
    fun screenModeAndMediaPortValidation_workAsSpecified() {
        assertEquals(ScreenMode.PC_MEDIA, ScreenMode.fromKey("media"))
        assertEquals(ScreenMode.PC_MEDIA, ScreenMode.fromKey("pc_media"))
        assertEquals(ScreenMode.AI, ScreenMode.fromKey("ai"))
        assertEquals(ScreenMode.APPS, ScreenMode.fromKey("apps"))
        assertEquals(ScreenMode.MAGIC_MIRROR, ScreenMode.fromKey("unknown_mode"))
        assertEquals(ScreenMode.MAGIC_MIRROR, ScreenMode.fromKey(null))

        assertEquals(1024, VisionPrefs.validateMediaPort(1024))
        assertEquals(8765, VisionPrefs.validateMediaPort(8765))
        assertEquals(65535, VisionPrefs.validateMediaPort(65535))
        assertEquals(8765, VisionPrefs.validateMediaPort(1023))
        assertEquals(8765, VisionPrefs.validateMediaPort(0))
        assertEquals(8765, VisionPrefs.validateMediaPort(-5))
        assertEquals(8765, VisionPrefs.validateMediaPort(65536))
    }

    @Test
    fun hostStatsParseAndRejectIncomplete() {
        val ok = MediaProtocol.parseLine(
            """{"type":"host_stats","cpu_percent":12.5,"ram_used_mb":4000,"ram_total_mb":8000,"disk_used_percent":40,"uptime_hours":2.5}"""
        ) as MediaProtocol.ParseResult.Ok
        val stats = (ok.message as MediaProtocol.MediaMessage.HostStatsMessage).stats
        assertEquals(4000, stats.ramUsedMb)
        assertEquals(null, stats.batteryPercent)
        assertTrue(MediaProtocol.parseLine("""{"type":"host_stats"}""") is MediaProtocol.ParseResult.Error)
    }
}

