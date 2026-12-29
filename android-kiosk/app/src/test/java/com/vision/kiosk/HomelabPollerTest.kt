package com.vision.kiosk

import com.vision.kiosk.data.ApiResult
import com.vision.kiosk.data.HomelabApiClient
import com.vision.kiosk.data.HomelabPoller
import com.vision.kiosk.model.HomelabState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class HomelabPollerTest {

    private lateinit var server: MockWebServer
    private lateinit var poller: HomelabPoller
    private lateinit var baseUrl: String
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val states = mutableListOf<HomelabState>()
    private val unavailable = mutableListOf<String>()

    private fun stateJson(cpu: Double) = """
        {
          "timestamp": "2026-11-28T23:00:00Z",
          "host": { "cpu_percent": $cpu, "ram_used_mb": 1, "ram_total_mb": 2, "temp_c": 40.0, "disk_used_percent": 10.0, "uptime_hours": 1 },
          "services": [], "actions": [], "todos": []
        }
    """.trimIndent()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        baseUrl = server.url("/").toString().removeSuffix("/")
        states.clear()
        unavailable.clear()
        poller = HomelabPoller(
            client = HomelabApiClient(),
            scope = scope,
            onState = { synchronized(states) { states.add(it) } },
            onUnavailable = { synchronized(unavailable) { unavailable.add(it) } }
        )
        poller.setTarget(baseUrl, "")
    }

    @After
    fun tearDown() {
        poller.stop()
        server.shutdown()
    }

    private fun enqueueOk(cpu: Double) {
        server.enqueue(
            MockResponse().setResponseCode(200)
                .addHeader("Content-Type", "application/json")
                .setBody(stateJson(cpu))
        )
    }

    @Test
    fun refreshNow_collectsCpuHistoryRollingMax30() = runBlocking {
        repeat(35) { i -> enqueueOk(cpu = i.toDouble()) }
        repeat(35) {
            val result = poller.refreshNow()
            assertTrue(result is ApiResult.Success)
        }
        val history = poller.cpuHistory()
        assertEquals(30, history.size)
        assertEquals(5f, history.first())   // 0..4 elendi, en eskisi 5
        assertEquals(34f, history.last())   // en yeni sonda
    }

    @Test
    fun refreshNow_offlineThenServerUp_autoRecovers() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(500).setBody("down"))
        enqueueOk(cpu = 42.0)

        val bad = poller.refreshNow()
        assertTrue("HTTP 500 -> Error beklenir, gelen: $bad", bad is ApiResult.Error)
        assertEquals(1, unavailable.size)

        val good = poller.refreshNow()
        assertTrue("Sunucu açılınca otomatik toparlanmalı, gelen: $good", good is ApiResult.Success)
        assertEquals(42f, poller.cpuHistory().single())
        assertEquals(1, states.size)
        assertEquals(1, unavailable.size) // hata sayacı artmaz, state akışı devam eder
    }

    @Test
    fun refreshNow_invalidUrl_reportsOfflineWithoutCrash() = runBlocking {
        val result = HomelabPoller(HomelabApiClient(), scope).refreshNow() // baseUrl boş
        assertTrue(result is ApiResult.Offline)
    }

    @Test
    fun start_runsFirstPollImmediatelyAndStopHalts() = runBlocking {
        enqueueOk(cpu = 7.5)
        poller.start(baseUrl, "", pollIntervalSec = 60) // ilk poll anında, sonra 60 sn bekler
        assertTrue(poller.isRunning)
        withTimeout(10_000) {
            while (states.isEmpty()) delay(25)
        }
        poller.stop()
        assertFalse(poller.isRunning)
        assertEquals(listOf(7.5f), poller.cpuHistory())
        assertEquals(7.5, poller.lastState()!!.host!!.cpuPercent, 0.0001)
    }

    @Test
    fun setPollInterval_isCoercedToValidRange() {
        poller.setPollInterval(0)
        assertEquals(1, poller.currentIntervalSec())
        poller.setPollInterval(999)
        assertEquals(60, poller.currentIntervalSec())
        poller.setPollInterval(5)
        assertEquals(5, poller.currentIntervalSec())
    }

    @Test
    fun backoffDelaySec_escalatesAndRelaxesProperly() {
        assertEquals(3, HomelabPoller.backoffDelaySec(0, baseIntervalSec = 3, relaxed = false))
        assertEquals(15, HomelabPoller.backoffDelaySec(0, baseIntervalSec = 3, relaxed = true))
        assertEquals(30, HomelabPoller.backoffDelaySec(0, baseIntervalSec = 30, relaxed = true))

        assertEquals(3, HomelabPoller.backoffDelaySec(1, baseIntervalSec = 3))
        assertEquals(6, HomelabPoller.backoffDelaySec(2, baseIntervalSec = 3))
        assertEquals(12, HomelabPoller.backoffDelaySec(3, baseIntervalSec = 3))
        assertEquals(30, HomelabPoller.backoffDelaySec(4, baseIntervalSec = 3))
        assertEquals(60, HomelabPoller.backoffDelaySec(5, baseIntervalSec = 3))
        assertEquals(60, HomelabPoller.backoffDelaySec(9, baseIntervalSec = 3))
    }

    @Test
    fun start_withBlankUrl_skipsUnavailableSpam() = runBlocking {
        poller.start(baseUrl = "", apiKey = "", pollIntervalSec = 1)
        delay(200)
        poller.stop()
        assertEquals(0, unavailable.size)
        assertEquals(0, states.size)
    }

    @Test
    fun setBackgroundRelaxed_relaxesHealthyDelayOnly() = runBlocking {
        poller.setPollInterval(3)
        poller.setBackgroundRelaxed(true)
        assertEquals(15, poller.currentNextDelaySec())

        enqueueOk(cpu = 11.0)
        poller.refreshNow()
        assertEquals(0, poller.consecutiveFailures())
        assertEquals(15, poller.currentNextDelaySec())

        poller.setBackgroundRelaxed(false)
        assertEquals(3, poller.currentNextDelaySec())
    }
}
