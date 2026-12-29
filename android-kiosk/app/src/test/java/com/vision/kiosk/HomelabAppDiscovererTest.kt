package com.vision.kiosk

import com.vision.kiosk.data.HomelabAppDiscoverer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomelabAppDiscovererTest {

    @Test
    fun discoverReachable_returnsOnlyOpenPorts() = runBlocking {
        val openPorts = setOf(80, 5100, 7878)
        val discoverer = HomelabAppDiscoverer { host, port, _ ->
            host == "192.168.1.20" && port in openPorts
        }

        val found = discoverer.discoverReachable("192.168.1.20")
        assertEquals(setOf("casaos", "onyx", "radarr"), found.map { it.id }.toSet())
    }

    @Test
    fun discoverReachable_returnsEmptyWhenAllClosedOrHostBlank() = runBlocking {
        val closed = HomelabAppDiscoverer { _, _, _ -> false }
        assertTrue(closed.discoverReachable("192.168.1.20").isEmpty())
        assertTrue(closed.discoverReachable("   ").isEmpty())
    }

    @Test
    fun extractHostPort_handlesDefaultAndExplicitPorts() {
        assertEquals("192.168.1.20" to 80, HomelabAppDiscoverer.extractHostPort("http://192.168.1.20/"))
        assertEquals("192.168.1.20" to 5100, HomelabAppDiscoverer.extractHostPort("http://192.168.1.20:5100"))
        assertEquals("example.com" to 443, HomelabAppDiscoverer.extractHostPort("https://example.com/app"))
        assertNull(HomelabAppDiscoverer.extractHostPort("javascript:alert(1)"))
    }
}
