package com.vision.kiosk

import com.vision.kiosk.util.HomelabHeadline
import org.junit.Assert.assertEquals
import org.junit.Test

class HomelabHeadlineTest {
    @Test
    fun picksMostImportantProblem() {
        assertEquals(HomelabHeadline.Kind.OK, HomelabHeadline.of(40.0, false, 50.0, 0))
        assertEquals(HomelabHeadline.Kind.DISK_FULL, HomelabHeadline.of(91.0, true, 95.0, 2))
        assertEquals(HomelabHeadline.Kind.HOT, HomelabHeadline.of(40.0, true, 95.0, 2))
        assertEquals(HomelabHeadline.Kind.RAM_FULL, HomelabHeadline.of(40.0, false, 90.0, 2))
        assertEquals(HomelabHeadline.Kind.SERVICE_DOWN, HomelabHeadline.of(40.0, false, 50.0, 1))
    }
}
