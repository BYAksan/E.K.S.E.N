package com.vision.kiosk.media

import com.vision.kiosk.model.MediaCommand
import com.vision.kiosk.model.WorkNotificationItem
import com.vision.kiosk.ui.MediaDisplayHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaProtocolV2Test {

    @Test
    fun v2Limits_matchProtocolContract() {
        assertEquals(393_216, MediaProtocol.MAX_LINE_BYTES)
        assertEquals(262_144, MediaProtocol.MAX_ART_B64_BYTES)
        assertEquals(1280, MediaDisplayHelper.MAX_ARTWORK_PX)
    }

    @Test
    fun roundtrip_deckExecAndWorkNotifications() {
        val deckExec = MediaProtocol.MediaMessage.DeckExecMessage("focus_teams")
        val notifs = MediaProtocol.MediaMessage.WorkNotificationsMessage(
            items = listOf(
                WorkNotificationItem(
                    id = "wn-101",
                    deviceId = "",
                    deviceName = "",
                    app = "Teams",
                    title = "Ahmet Yılmaz",
                    body = "Toplantı 5 dk sonra",
                    timestamp = "14:25",
                    focusButtonId = "focus_teams"
                ),
                WorkNotificationItem(
                    id = "wn-102",
                    deviceId = "",
                    deviceName = "",
                    app = "Outlook",
                    title = "Haftalık Rapor",
                    body = "Yeni e-posta",
                    timestamp = "14:12",
                    focusButtonId = null
                )
            )
        )

        for (msg in listOf(deckExec, notifs)) {
            val encoded = MediaProtocol.serialize(msg)
            assertFalse(encoded.contains('\n'))
            assertFalse(encoded.contains('\r'))
            val parsed = MediaProtocol.parseLine(encoded)
            assertTrue("Expected Ok for $encoded, got $parsed", parsed is MediaProtocol.ParseResult.Ok)
            assertEquals(msg, (parsed as MediaProtocol.ParseResult.Ok).message)
        }
    }

    @Test
    fun parsePcAgentExactWirePayloads_succeed() {
        val notifJson = """
            {"type":"work_notifications","items":[{"id":"wn-1","app":"Teams","title":"T","body":"B","timestamp":"10:00","focus_button_id":null}]}
        """.trim()
        val parsedNotif = MediaProtocol.parseLine(notifJson) as MediaProtocol.ParseResult.Ok
        val notifMsg = parsedNotif.message as MediaProtocol.MediaMessage.WorkNotificationsMessage
        assertEquals(1, notifMsg.items.size)
        assertNull(notifMsg.items.first().focusButtonId)

    }

    @Test
    fun oldAgentDeckFrames_areIgnoredWithoutError() {
        for (raw in listOf(
            """{"type":"deck_state","states":{"mic_mute":"muted"}}""",
            """{"type":"deck_result","button_id":"mic_mute","ok":false,"message":"x"}"""
        )) {
            val parsed = MediaProtocol.parseLine(raw) as MediaProtocol.ParseResult.Ok
            assertEquals(MediaProtocol.MediaMessage.Ignored, parsed.message)
        }
    }

    @Test
    fun roundtrip_extendedVolumeCommands() {
        for (cmd in listOf(
            MediaCommand.PLAY_PAUSE,
            MediaCommand.NEXT,
            MediaCommand.PREVIOUS,
            MediaCommand.VOLUME_UP,
            MediaCommand.VOLUME_DOWN,
            MediaCommand.VOLUME_MUTE
        )) {
            val line = MediaProtocol.encodeCommand(cmd)
            val parsed = MediaProtocol.parseLine(line) as MediaProtocol.ParseResult.Ok
            assertEquals(MediaProtocol.MediaMessage.CommandMessage(cmd), parsed.message)
        }
    }

    @Test
    fun parseV2_rejectsMalformedFrames() {
        val badInputs = listOf(
            """{"type":"deck_exec","button_id":""}""",
            """{"type":"deck_exec"}""",
            """{"type":"work_notifications","items":"nope"}""",
            """{"type":"work_notifications","items":[{"id":"","app":"Teams"}]}"""
        )
        for (raw in badInputs) {
            val res = MediaProtocol.parseLine(raw)
            assertTrue("Expected Error for $raw, got $res", res is MediaProtocol.ParseResult.Error)
        }
    }
}
