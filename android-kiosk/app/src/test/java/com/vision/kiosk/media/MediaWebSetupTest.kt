package com.vision.kiosk.media

import com.vision.kiosk.model.PairResult
import com.vision.kiosk.model.PairedMediaDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaWebSetupTest {
    private var seenPin: String? = null
    private val setup = MediaWebSetup(
        agentZip = { byteArrayOf(1, 2, 3) },
        pair = { pin, id, _ ->
            seenPin = pin
            if (pin == "123456") {
                PairResult.Success(PairedMediaDevice(id, "PC", "hash", 0L), "abc123")
            } else {
                PairResult.Error(MediaProtocol.ERR_INVALID_PIN)
            }
        },
        newDeviceId = { "web-1" }
    )

    private fun call(method: String, path: String, body: String = "") =
        setup.handle(method, path, body, "10.0.0.2", "192.168.1.60", 8765)

    @Test
    fun rootShowsPinFormWithoutPairing() {
        val res = call("GET", "/")
        assertEquals("200 OK", res.status)
        assertTrue(res.html.contains("name=\"pin\""))
        assertEquals(null, seenPin)
    }

    @Test
    fun wrongPinGivesNoDownload() {
        val res = call("POST", "/bagla", "pin=000000")
        assertEquals("403 Forbidden", res.status)
        assertTrue(!res.html.contains("download="))
    }

    @Test
    fun correctPinOffersInstallerForThisTablet() {
        val res = call("POST", "/bagla", "pin=123456")
        assertEquals("200 OK", res.status)
        assertTrue(res.html.contains("download=\"tablete-baglan.sh\""))
        val script = setup.installScript(byteArrayOf(1, 2, 3), "web-1", "abc123", "192.168.1.60", 8765)
        assertTrue(script.startsWith("#!/usr/bin/env bash"))
        assertTrue(script.contains("\"last_host\": \"192.168.1.60\""))
    }
}
