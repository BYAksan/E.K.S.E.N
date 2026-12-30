package com.vision.kiosk.util

import java.util.Calendar

/** Teams/Outlook bildirimlerinin gösterildiği hafta içi aralığı. Hafta sonu hiç gösterilmez. */
object WorkHours {
    private fun isWorkDay(time: Calendar): Boolean {
        val day = time.get(Calendar.DAY_OF_WEEK)
        return day != Calendar.SATURDAY && day != Calendar.SUNDAY
    }

    /** [start] dahil, [end] hariç; ikisi de gün içi dakika. start >= end ise hiç açık değildir. */
    fun isOpen(now: Calendar, start: Int, end: Int): Boolean {
        val minute = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
        return isWorkDay(now) && minute >= start && minute < end
    }
}
