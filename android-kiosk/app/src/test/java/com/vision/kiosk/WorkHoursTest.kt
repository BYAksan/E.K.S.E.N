package com.vision.kiosk

import com.vision.kiosk.util.WorkHours
import java.util.Calendar
import java.util.GregorianCalendar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkHoursTest {
    private val start = 9 * 60
    private val end = 18 * 60

    /** Ocak 2027: 1 Cuma, 2 Cumartesi, 4 Pazartesi. */
    private fun at(day: Int, hour: Int, minute: Int = 0) =
        GregorianCalendar(2027, Calendar.JANUARY, day, hour, minute)

    @Test
    fun `open only on weekdays between start and end`() {
        assertFalse(WorkHours.isOpen(at(4, 8, 59), start, end))
        assertTrue(WorkHours.isOpen(at(4, 9), start, end))
        assertTrue(WorkHours.isOpen(at(1, 17, 59), start, end))
        assertFalse(WorkHours.isOpen(at(1, 18), start, end))
        assertFalse(WorkHours.isOpen(at(2, 12), start, end))
        assertFalse(WorkHours.isOpen(at(3, 12), start, end))
    }

    @Test
    fun `next change skips the weekend`() {
        assertEquals(at(4, 9), WorkHours.nextChange(at(4, 7), start, end))
        assertEquals(at(4, 18), WorkHours.nextChange(at(4, 9), start, end))
        assertEquals(at(4, 9), WorkHours.nextChange(at(1, 18), start, end))
        assertEquals(at(4, 9), WorkHours.nextChange(at(2, 12), start, end))
        assertNull(WorkHours.nextChange(at(4, 7), end, start))
    }
}
