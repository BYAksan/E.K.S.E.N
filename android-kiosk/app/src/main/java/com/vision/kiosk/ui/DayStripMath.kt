package com.vision.kiosk.ui

/** Gün şeridinin saf hesapları. Eksen 06:00 - 24:00 arasıdır. */
object DayStripMath {
    const val START_MINUTES = 6 * 60
    const val END_MINUTES = 24 * 60

    data class Task(val minutes: Int, val title: String, val done: Boolean)

    /** "9:30" / "14:30" -> dakika; başka biçimler için null. */
    fun parseMinutes(value: String?): Int? {
        val match = Regex("""^\s*(\d{1,2})[:.](\d{2})\s*$""").find(value ?: return null) ?: return null
        val hour = match.groupValues[1].toInt()
        val minute = match.groupValues[2].toInt()
        return if (hour < 24 && minute < 60) hour * 60 + minute else null
    }

    fun fraction(minutes: Int): Float =
        ((minutes - START_MINUTES).toFloat() / (END_MINUTES - START_MINUTES)).coerceIn(0f, 1f)

    /** Henüz zamanı gelmemiş ve bitmemiş ilk iş. */
    fun next(tasks: List<Task>, nowMinutes: Int): Task? =
        tasks.filter { !it.done && it.minutes > nowMinutes }.minByOrNull { it.minutes }

    /** Şimdiki saatten sonra yağış olasılığı %50'yi ilk geçen saat; yoksa null. */
    fun nextRainHour(rainByHour: List<Int>, nowMinutes: Int): Int? =
        (nowMinutes / 60 + 1 until rainByHour.size).firstOrNull { rainByHour[it] >= 50 }

    fun remaining(minutes: Int): String = when {
        minutes < 60 -> "$minutes dk sonra"
        minutes % 60 == 0 -> "${minutes / 60} sa sonra"
        else -> "${minutes / 60} sa ${minutes % 60} dk sonra"
    }
}
