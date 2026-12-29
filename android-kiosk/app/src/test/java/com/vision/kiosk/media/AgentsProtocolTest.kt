package com.vision.kiosk.media

import com.vision.kiosk.model.AgentState
import org.junit.Assert.assertEquals
import org.junit.Test

class AgentsProtocolTest {
    @Test
    fun agentsFrame_parsesKnownStatesAndSkipsUnknown() {
        val result = MediaProtocol.parseLine(
            """{"type":"agents","items":[{"app":"Claude","title":"Logo","state":"maybe_waiting"},{"app":"X","title":"y","state":"yeni"}]}"""
        )
        val message = (result as MediaProtocol.ParseResult.Ok).message as MediaProtocol.MediaMessage.AgentsMessage
        assertEquals(listOf(AgentState.MAYBE_WAITING), message.items.map { it.state })
    }
}
