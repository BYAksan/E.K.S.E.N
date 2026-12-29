package com.vision.kiosk.util

import java.util.Calendar

/** Hafta içi mesai aralığı. Hafta sonu hiç açık değildir. */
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

    /** Durumun bir sonraki değişeceği an; aralık boşsa null. */
    fun nextChange(now: Calendar, start: Int, end: Int): Calendar? {
        if (start >= end) return null
        for (dayOffset in 0..7) {
            for (minute in intArrayOf(start, end)) {
                val at = (now.clone() as Calendar).apply {
                    add(Calendar.DAY_OF_MONTH, dayOffset)
                    set(Calendar.HOUR_OF_DAY, minute / 60)
                    set(Calendar.MINUTE, minute % 60)
                    set(Calendar.SECOND, 0)
                    set(Calendar.MILLISECOND, 0)
                }
                if (isWorkDay(at) && at.after(now)) return at
            }
        }
        return null
    }
}
