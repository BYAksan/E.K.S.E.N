package com.vision.kiosk.media

import com.vision.kiosk.model.PairResult
import com.vision.kiosk.model.PairedMediaDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaWebSetupTest {
    private var fakeNowMs: Long = 1_700_000_000_000L
    private var seenPin: String? = null
    private var pairCalls: Int = 0
    private val setup = MediaWebSetup(
        agentZip = { byteArrayOf(1, 2, 3) },
        pair = { pin, id, _ ->
            pairCalls++
            seenPin = pin
            if (pin == "123456") {
                PairResult.Success(PairedMediaDevice(id, "PC", "hash", 0L), "abc123")
            } else {
                PairResult.Error(MediaProtocol.ERR_INVALID_PIN)
            }
        },
        newDeviceId = { "web-1" },
        nowMs = { fakeNowMs }
    )

    private val sameOriginHeaders = mapOf(
        "Host" to "192.168.1.60:8765",
        "Origin" to "http://192.168.1.60:8765",
        "Referer" to "http://192.168.1.60:8765/",
        "Sec-Fetch-Site" to "same-origin"
    )

    private fun call(
        method: String,
        path: String,
        body: String = "",
        headers: Map<String, String> = emptyMap()
    ) = setup.handle(method, path, body, "10.0.0.2", "192.168.1.60", 8765, headers)

    private fun extractCsrf(html: String): String {
        val match = Regex("""<input type="hidden" name="csrf" value="([0-9a-f]{64})">""").find(html)
        assertNotNull("Expected hidden csrf input in HTML", match)
        return match!!.groupValues[1]
    }

    @Test
    fun rootShowsPinFormWithCsrfWithoutPairing() {
        val res = call("GET", "/")
        assertEquals("200 OK", res.status)
        assertTrue(res.html.contains("name=\"pin\""))
        extractCsrf(res.html)
        assertEquals(null, seenPin)
        assertEquals(0, pairCalls)
    }

    @Test
    fun wrongPinGivesNoDownload() {
        val csrf = extractCsrf(call("GET", "/").html)
        val res = call("POST", "/bagla", "pin=000000&csrf=$csrf", sameOriginHeaders)
        assertEquals("403 Forbidden", res.status)
        assertFalse(res.html.contains("download="))
        assertEquals(1, pairCalls)
        assertEquals("000000", seenPin)
        // Re-rendered error form provides a fresh CSRF token
        extractCsrf(res.html)
    }

    @Test
    fun correctPinOffersInstallerForThisTablet() {
        val csrf = extractCsrf(call("GET", "/").html)
        val res = call("POST", "/bagla", "pin=123456&csrf=$csrf", sameOriginHeaders)
        assertEquals("200 OK", res.status)
        assertTrue(res.html.contains("download=\"tablete-baglan.sh\""))
        assertEquals(1, pairCalls)
        val script = setup.installScript(byteArrayOf(1, 2, 3), "web-1", "abc123", "192.168.1.60", 8765)
        assertTrue(script.startsWith("#!/usr/bin/env bash"))
        assertTrue(script.contains("\"last_host\": \"192.168.1.60\""))
    }

    @Test
    fun windowsBrowserGetsDoubleClickFile() {
        val csrf = extractCsrf(call("GET", "/").html)
        val res = call(
            "POST", "/bagla", "pin=123456&csrf=$csrf",
            sameOriginHeaders + ("User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
        )
        assertTrue(res.html.contains("download=\"tablete-baglan.cmd\""))
        val script = setup.windowsScript(byteArrayOf(1, 2, 3), "web-1", "abc123", "192.168.1.60", 8765)
        assertTrue(script.startsWith("@echo off\r\n"))
        assertTrue(script.contains("\r\n#PY#\r\n"))
        assertTrue(script.contains("""check_pairing("192.168.1.60", 8765, load_config(config), verify_server=True)"""))
        assertTrue(!script.contains("powershell", ignoreCase = true))
        java.io.File("build/windows-sample.cmd").writeText(script)
    }

    @Test
    fun missingInvalidExpiredOrReplayedCsrfRejectsWithoutCallingPair() {
        // Missing CSRF
        val missingRes = call("POST", "/bagla", "pin=123456", sameOriginHeaders)
        assertEquals("403 Forbidden", missingRes.status)
        assertEquals(0, pairCalls)

        // Forged CSRF
        val wrongCsrfRes = call("POST", "/bagla", "pin=123456&csrf=${"0".repeat(64)}", sameOriginHeaders)
        assertEquals("403 Forbidden", wrongCsrfRes.status)
        assertEquals(0, pairCalls)

        // Expired CSRF
        val expiredToken = extractCsrf(call("GET", "/").html)
        fakeNowMs += MediaWebSetup.CSRF_TTL_MS
        val expiredRes = call("POST", "/bagla", "pin=123456&csrf=$expiredToken", sameOriginHeaders)
        assertEquals("403 Forbidden", expiredRes.status)
        assertEquals(0, pairCalls)

        // Valid token cannot be replayed after consumption
        val freshToken = extractCsrf(call("GET", "/").html)
        assertEquals("200 OK", call("POST", "/bagla", "pin=123456&csrf=$freshToken", sameOriginHeaders).status)
        assertEquals(1, pairCalls)
        val replayRes = call("POST", "/bagla", "pin=123456&csrf=$freshToken", sameOriginHeaders)
        assertEquals("403 Forbidden", replayRes.status)
        assertEquals(1, pairCalls)
    }

    @Test
    fun crossOriginHeadersRejectWithoutCallingPair() {
        val badHeaderSets = listOf(
            sameOriginHeaders + ("Sec-Fetch-Site" to "cross-site"),
            sameOriginHeaders + ("Sec-Fetch-Site" to "same-site"),
            sameOriginHeaders + ("Origin" to "http://evil.example"),
            sameOriginHeaders + ("Origin" to "null"),
            sameOriginHeaders + ("Origin" to "http://192.168.1.60:9999"),
            sameOriginHeaders + ("Referer" to "http://evil.example/form")
        )
        for (badHeaders in badHeaderSets) {
            val csrf = extractCsrf(call("GET", "/").html)
            val res = call("POST", "/bagla", "pin=000000&csrf=$csrf", badHeaders)
            assertEquals("Expected 403 for headers $badHeaders", "403 Forbidden", res.status)
            assertEquals("pair must not be called for headers $badHeaders", 0, pairCalls)
        }
    }

    @Test
    fun legacyBrowserWithoutFetchHeadersSucceedsWithValidCsrf() {
        val csrf = extractCsrf(call("GET", "/").html)
        val res = call(
            "POST",
            "/bagla",
            "pin=123456&csrf=$csrf",
            headers = mapOf("Host" to "192.168.1.60:8765")
        )
        assertEquals("200 OK", res.status)
        assertTrue(res.html.contains("download=\"tablete-baglan.sh\""))
        assertEquals(1, pairCalls)
    }

    @Test
    fun multipleTabsKeepRecentCsrfTokensValid() {
        val tab1Token = extractCsrf(call("GET", "/").html)
        val tab2Token = extractCsrf(call("GET", "/").html)
        assertTrue(tab1Token != tab2Token)

        val res1 = call("POST", "/bagla", "pin=123456&csrf=$tab1Token", sameOriginHeaders)
        assertEquals("200 OK", res1.status)
        val res2 = call("POST", "/bagla", "pin=123456&csrf=$tab2Token", sameOriginHeaders)
        assertEquals("200 OK", res2.status)
        assertEquals(2, pairCalls)
    }
}
