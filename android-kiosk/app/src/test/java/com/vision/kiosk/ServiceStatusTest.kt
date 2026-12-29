package com.vision.kiosk

import com.vision.kiosk.util.ServiceHealth
import com.vision.kiosk.util.ServiceStatus
import org.junit.Assert.assertEquals
import org.junit.Test

class ServiceStatusTest {

    @Test
    fun runningWords_areRunning() {
        for (s in listOf("running", "RUNNING", " active ", "ok", "up", "healthy", "online")) {
            assertEquals(ServiceHealth.RUNNING, ServiceStatus.classify(s))
        }
    }

    @Test
    fun warningWords_areWarning() {
        for (s in listOf("warning", "degraded", "WARN", "flapping", "restarting")) {
            assertEquals(ServiceHealth.WARNING, ServiceStatus.classify(s))
        }
    }

    @Test
    fun unknownOrEmpty_isDown() {
        for (s in listOf("stopped", "down", "failed", "exited", "error", "")) {
            assertEquals(ServiceHealth.DOWN, ServiceStatus.classify(s))
        }
    }
}
