package com.vision.kiosk

import com.vision.kiosk.data.ApiResult
import com.vision.kiosk.data.HomelabApiClient
import com.vision.kiosk.data.HomelabJsonParser
import com.vision.kiosk.data.HomelabParseException
import com.vision.kiosk.model.TodoItem
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.net.ServerSocket
import java.util.concurrent.TimeUnit

class HomelabApiClientTest {

    private lateinit var server: MockWebServer
    private lateinit var client: HomelabApiClient
    private lateinit var baseUrl: String

    private val fullStateJson = """
        {
          "timestamp": "2026-11-28T23:00:00Z",
          "host": {
            "cpu_percent": 18.4,
            "ram_used_mb": 2140,
            "ram_total_mb": 8192,
            "temp_c": 46.5,
            "disk_used_percent": 54.2,
            "uptime_hours": 312
          },
          "services": [
            { "name": "adguard", "status": "running" },
            { "name": "jellyfin", "status": "running" },
            { "name": "nginx", "status": "stopped" }
          ],
          "actions": [
            { "id": "restart_jellyfin", "label": "Jellyfin Yeniden Başlat", "category": "service", "confirm_required": true },
            { "id": "check_updates", "label": "Güncellemeleri Kontrol Et", "category": "info", "confirm_required": false }
          ],
          "todos": [
            { "id": "t1", "title": "Sunucu disk temizliği", "done": false },
            { "id": "t2", "title": "Docker imajlarını kontrol et", "done": true }
          ],
          "notifications": [
            { "id": "n1", "source": "grafana", "title": "Yüksek CPU", "body": "CPU %90", "timestamp": "2026-11-28T22:59:00Z" }
          ],
          "tickers": [
            { "symbol": "BTC", "price": 67250.5, "change_percent": -1.25 }
          ],
          "news": [
            { "title": "Haber başlığı", "source": "aa", "url": "https://example.com/haber" }
          ]
        }
    """.trimIndent()

    private val minimalStateJson = """
        {
          "timestamp": "2026-11-28T23:05:00Z",
          "host": null,
          "services": [],
          "actions": [],
          "todos": []
        }
    """.trimIndent()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        client = HomelabApiClient()
        baseUrl = server.url("/").toString().removeSuffix("/")
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun enqueueJson(code: Int = 200, body: String) {
        server.enqueue(
            MockResponse()
                .setResponseCode(code)
                .addHeader("Content-Type", "application/json")
                .setBody(body)
        )
    }

    private fun takeRequest() = server.takeRequest(3, TimeUnit.SECONDS)!!

    // ---------- GET /api/state ----------

    @Test
    fun fetchState_fullJson_parsesAllFieldsIncludingV2() = runBlocking {
        enqueueJson(body = fullStateJson)
        val result = client.fetchState(baseUrl, "key")
        assertTrue("Beklenen Success, gelen: $result", result is ApiResult.Success)
        val state = (result as ApiResult.Success).data

        assertEquals("/api/state", takeRequest().path)
        assertEquals("2026-11-28T23:00:00Z", state.timestamp)
        assertNotNull(state.host)
        val host = state.host!!
        assertEquals(18.4, host.cpuPercent, 0.0001)
        assertEquals(2140, host.ramUsedMb)
        assertEquals(8192, host.ramTotalMb)
        assertEquals(46.5, host.tempC, 0.0001)
        assertEquals(54.2, host.diskUsedPercent, 0.0001)
        assertEquals(312, host.uptimeHours)

        assertEquals(3, state.services.size)
        assertEquals("nginx", state.services[2].name)
        assertEquals("stopped", state.services[2].status)

        assertEquals(2, state.actions.size)
        assertEquals("restart_jellyfin", state.actions[0].id)
        assertTrue(state.actions[0].confirmRequired)
        assertFalse(state.actions[1].confirmRequired)

        assertEquals(2, state.todos.size)
        assertEquals("t1", state.todos[0].id)
        assertFalse(state.todos[0].done)
        assertFalse("Sunucu to-do'ları isLocal=false olmalı", state.todos[0].isLocal)
        assertTrue(state.todos[1].done)

        assertEquals(1, state.notifications.size)
        assertEquals("grafana", state.notifications[0].source)
        assertEquals(1, state.tickers.size)
        assertEquals("BTC", state.tickers[0].symbol)
        assertEquals(-1.25, state.tickers[0].changePercent, 0.0001)
        assertEquals(1, state.news.size)
        assertEquals("https://example.com/haber", state.news[0].url)
    }

    @Test
    fun fetchState_minimalJson_v2FieldsAreEmptyAndHostNull() = runBlocking {
        enqueueJson(body = minimalStateJson)
        val result = client.fetchState(baseUrl, "")
        assertTrue(result is ApiResult.Success)
        val state = (result as ApiResult.Success).data
        assertEquals("2026-11-28T23:05:00Z", state.timestamp)
        assertNull(state.host)
        assertTrue(state.services.isEmpty())
        assertTrue(state.actions.isEmpty())
        assertTrue(state.todos.isEmpty())
        assertTrue(state.notifications.isEmpty())
        assertTrue(state.tickers.isEmpty())
        assertTrue(state.news.isEmpty())
    }

    @Test
    fun fetchState_trailingSlashInBaseUrl_isTrimmed() = runBlocking {
        enqueueJson(body = minimalStateJson)
        val result = client.fetchState("$baseUrl///", "")
        assertTrue(result is ApiResult.Success)
        assertEquals("/api/state", takeRequest().path)
    }

    // ---------- X-API-Key ----------

    @Test
    fun apiKeyPresent_headerIsSent() = runBlocking {
        enqueueJson(body = minimalStateJson)
        client.fetchState(baseUrl, "secret-123")
        assertEquals("secret-123", takeRequest().getHeader("X-API-Key"))
    }

    @Test
    fun apiKeyBlank_headerIsNotSent() = runBlocking {
        enqueueJson(body = minimalStateJson)
        client.fetchState(baseUrl, "   ")
        assertNull(takeRequest().getHeader("X-API-Key"))
    }

    // ---------- POST aksiyon / to-do ----------

    @Test
    fun executeAction_postsEmptyJsonToCorrectPath() = runBlocking {
        enqueueJson(body = """{ "ok": true, "message": "Jellyfin yeniden başlatıldı" }""")
        val result = client.executeAction(baseUrl, "k", "restart_jellyfin")
        val request = takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/actions/restart_jellyfin", request.path)
        assertEquals("{}", request.body.readUtf8())
        assertEquals("k", request.getHeader("X-API-Key"))
        assertTrue(result is ApiResult.Success)
        val actionResult = (result as ApiResult.Success).data
        assertTrue(actionResult.ok)
        assertEquals("Jellyfin yeniden başlatıldı", actionResult.message)
    }

    // ---------- Hata durumları: asla çökme ----------

    @Test
    fun http401_returnsErrorWithCode() = runBlocking {
        enqueueJson(code = 401, body = """{ "detail": "unauthorized" }""")
        val result = client.fetchState(baseUrl, "wrong")
        assertTrue(result is ApiResult.Error)
        val error = result as ApiResult.Error
        assertEquals(401, error.code)
        assertTrue(error.message.contains("401"))
    }

    @Test
    fun http500_returnsErrorWithCode() = runBlocking {
        enqueueJson(code = 500, body = "internal error")
        val result = client.executeAction(baseUrl, "", "x")
        assertTrue(result is ApiResult.Error)
        assertEquals(500, (result as ApiResult.Error).code)
    }

    @Test
    fun brokenJson_returnsErrorNotCrash() = runBlocking {
        enqueueJson(body = "{bu geçerli bir json değil")
        val result = client.fetchState(baseUrl, "")
        assertTrue("Bozuk JSON'da Error beklenir, gelen: $result", result is ApiResult.Error)
    }

    @Test
    fun blankBaseUrl_returnsOfflineWithoutNetwork() = runBlocking {
        val result = client.fetchState("   ", "")
        assertTrue(result is ApiResult.Offline)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun invalidBaseUrl_returnsOfflineWithoutNetwork() = runBlocking {
        for (bad in listOf("", "example.com", "ftp://192.168.1.10:8080", "http://", "https:// ")) {
            val result = client.fetchState(bad, "")
            assertTrue("'$bad' için Offline beklenir, gelen: $result", result is ApiResult.Offline)
        }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun unreachablePort_returnsOfflineNotCrash() = runBlocking {
        val closedPort = ServerSocket(0).use { it.localPort } // kapalı port
        val result = client.fetchState("http://127.0.0.1:$closedPort", "")
        assertTrue("Erişilemeyen portta Offline beklenir, gelen: $result", result is ApiResult.Offline)
    }

    // ---------- Parser doğrudan ----------

    @Test
    fun parser_invalidJson_throwsClearHomelabParseException() {
        try {
            HomelabJsonParser.parseState("not json at all")
            fail("HomelabParseException bekleniyordu")
        } catch (e: HomelabParseException) {
            assertTrue(e.message!!.contains("JSON"))
        }
    }

    @Test
    fun parser_emptyJson_throwsClearError() {
        try {
            HomelabJsonParser.parseState("   ")
            fail("HomelabParseException bekleniyordu")
        } catch (e: HomelabParseException) {
            assertNotNull(e.message)
        }
    }

    @Test
    fun parser_wrongFieldTypes_doesNotCrashUsesDefaults() {
        val state = HomelabJsonParser.parseState(
            """{ "timestamp": 123, "host": "x", "services": "y", "todos": [ { "id": 5, "done": "evet" } ] }"""
        )
        // org.json sayıları string'e çevirir; çökmez, makul değer üretir
        assertEquals("123", state.timestamp)
        assertNull(state.host)
        assertTrue(state.services.isEmpty())
        assertEquals(1, state.todos.size)
        assertEquals("5", state.todos[0].id)
        assertFalse(state.todos[0].done)
        assertFalse(state.todos[0].isLocal)
    }

    @Test
    fun parser_notificationPriority_parsedWithDefaultNormal() {
        val state = HomelabJsonParser.parseState(
            """
            {
              "notifications": [
                { "id": "n1", "source": "grafana", "title": "A", "body": "", "timestamp": "2026-11-28T22:59:00Z", "priority": "critical" },
                { "id": "n2", "source": "mail", "title": "B", "body": "", "timestamp": "", "priority": "high" },
                { "id": "n3", "source": "rss", "title": "C", "body": "", "timestamp": "" },
                { "id": "n4", "source": "rss", "title": "D", "body": "", "timestamp": "", "priority": "  " }
              ]
            }
            """.trimIndent()
        )
        assertEquals(4, state.notifications.size)
        assertEquals("critical", state.notifications[0].priority)
        assertEquals("high", state.notifications[1].priority)
        assertEquals("normal", state.notifications[2].priority)
        assertEquals("  ", state.notifications[3].priority) // ham değer korunur, normalize hanya UI'da
    }

    @Test
    fun parser_todoDueTimeAndCategory_parsedBlankBecomesNull() {
        val state = HomelabJsonParser.parseState(
            """
            {
              "todos": [
                { "id": "t1", "title": "Toplantı", "done": false, "due_time": "14:30", "category": "İş" },
                { "id": "t2", "title": "Sadece başlık", "done": true, "due_time": "", "category": "" },
                { "id": "t3", "title": "Alanlar yok", "done": false }
              ]
            }
            """.trimIndent()
        )
        assertEquals(3, state.todos.size)
        assertEquals("14:30", state.todos[0].dueTime)
        assertEquals("İş", state.todos[0].category)
        assertNull(state.todos[1].dueTime)
        assertNull(state.todos[1].category)
        assertNull(state.todos[2].dueTime)
        assertNull(state.todos[2].category)
    }

    @Test
    fun fetchState_v2PriorityAndAgendaFields_endToEnd() = runBlocking {
        enqueueJson(
            body = """
            {
              "timestamp": "2026-11-29T09:00:00Z",
              "host": null,
              "services": [],
              "actions": [],
              "todos": [
                { "id": "t1", "title": "Doktor randevusu", "done": false, "due_time": "14:30", "category": "Kişisel" }
              ],
              "notifications": [
                { "id": "n1", "source": "teams", "title": "Acil müdahale", "body": "Özet", "timestamp": "2026-11-29T08:55:00Z", "priority": "urgent" }
              ]
            }
            """.trimIndent()
        )
        val result = client.fetchState(baseUrl, "")
        assertTrue(result is ApiResult.Success)
        val state = (result as ApiResult.Success).data
        assertEquals("urgent", state.notifications[0].priority)
        assertEquals("14:30", state.todos[0].dueTime)
        assertEquals("Kişisel", state.todos[0].category)
    }

    @Test
    fun parser_parseActionResult() {
        val ar = HomelabJsonParser.parseActionResult("""{ "ok": false, "message": "reddedildi" }""")
        assertFalse(ar.ok)
        assertEquals("reddedildi", ar.message)
    }
}
