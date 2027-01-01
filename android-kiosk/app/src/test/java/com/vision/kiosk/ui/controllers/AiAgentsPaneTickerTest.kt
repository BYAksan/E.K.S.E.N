package com.vision.kiosk.ui.controllers

import com.vision.kiosk.model.AgentState
import com.vision.kiosk.model.PcAgent
import org.junit.Assert.assertEquals
import org.junit.Test

class AiAgentsPaneTickerTest {

    private fun sampleAgent(removeAtMs: Long? = null) = PcAgent(
        app = "Claude",
        title = "Refactor cache",
        state = AgentState.WORKING,
        url = "",
        removeAtMs = removeAtMs
    )

    @Test
    fun tickOnce_withCountdownFetchesAgentsOnceAndSchedulesOneSecondDelay() {
        var fetchCalls = 0
        var rendered: List<PcAgent>? = null
        val agents = listOf(sampleAgent(removeAtMs = 1_700_000_010_000L))

        val delay = AiAgentsPane.tickOnce(
            showingAgents = true,
            fetchAgents = {
                fetchCalls++
                agents
            },
            onRender = { rendered = it }
        )

        assertEquals(1, fetchCalls)
        assertEquals(agents, rendered)
        assertEquals(AiAgentsPane.COUNTDOWN_REFRESH_MS, delay)
    }

    @Test
    fun tickOnce_withoutCountdownFetchesAgentsOnceAndSchedulesSlowDelay() {
        var fetchCalls = 0
        var rendered: List<PcAgent>? = null
        val agents = listOf(sampleAgent(removeAtMs = null))

        val delay = AiAgentsPane.tickOnce(
            showingAgents = true,
            fetchAgents = {
                fetchCalls++
                agents
            },
            onRender = { rendered = it }
        )

        assertEquals(1, fetchCalls)
        assertEquals(agents, rendered)
        assertEquals(AiAgentsPane.REFRESH_MS, delay)
    }

    @Test
    fun tickOnce_whenAgentsTabHiddenSkipsFetchAndRender() {
        var fetchCalls = 0
        var renderCalls = 0

        val delay = AiAgentsPane.tickOnce(
            showingAgents = false,
            fetchAgents = {
                fetchCalls++
                listOf(sampleAgent(removeAtMs = 1_700_000_010_000L))
            },
            onRender = { renderCalls++ }
        )

        assertEquals(0, fetchCalls)
        assertEquals(0, renderCalls)
        assertEquals(AiAgentsPane.REFRESH_MS, delay)
    }
}
