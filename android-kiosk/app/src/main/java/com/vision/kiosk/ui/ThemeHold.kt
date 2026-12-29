package com.vision.kiosk.ui

/**
 * Otomatik geçiş açıkken elle seçilen stilin ne kadar kalacağı.
 *
 * - Elle seçim, yeni bir yağmur/kar başlayana ya da gündüz/akşam dönene kadar kalır.
 * - Yağmur/kar yağarken seçim yapılırsa o yağışın stili, yağış bitene kadar geri gelmez.
 * - [SAME_EVENT_GAP_MS]'den kısa bir aradan sonra tekrar başlayan yağış aynı yağıştır.
 */
object ThemeHold {
    const val SAME_EVENT_GAP_MS = 3L * 60L * 60L * 1000L

    /** Zamanlar epoch milisaniye; 0 "yok" demektir. */
    data class State(
        val pickedAt: Long = 0,
        val rainStart: Long = 0,
        val rainSeen: Long = 0,
        val snowStart: Long = 0,
        val snowSeen: Long = 0,
        val rejectedRain: Long = 0,
        val rejectedSnow: Long = 0
    ) {
        val held get() = pickedAt > 0

        fun encode() = listOf(pickedAt, rainStart, rainSeen, snowStart, snowSeen, rejectedRain, rejectedSnow)
            .joinToString(",")

        companion object {
            fun decode(text: String?): State {
                val v = text?.split(",")?.map { it.toLongOrNull() ?: 0L }
                if (v == null || v.size != 7) return State()
                return State(v[0], v[1], v[2], v[3], v[4], v[5], v[6])
            }
        }
    }

    /** Hava bilgisini işler; [seenAt] bilginin alındığı an. */
    fun observe(state: State, group: WeatherGroup?, seenAt: Long): State {
        fun start(oldStart: Long, oldSeen: Long) =
            if (oldStart == 0L || seenAt - oldSeen > SAME_EVENT_GAP_MS) seenAt else oldStart
        return when (group) {
            WeatherGroup.RAIN -> state.copy(
                rainStart = start(state.rainStart, state.rainSeen), rainSeen = maxOf(seenAt, state.rainSeen)
            )
            WeatherGroup.SNOW -> state.copy(
                snowStart = start(state.snowStart, state.snowSeen), snowSeen = maxOf(seenAt, state.snowSeen)
            )
            else -> state
        }
    }

    /** Bir stile elle dokunuldu. [group] o anki (taze) hava. */
    fun pick(state: State, now: Long, group: WeatherGroup?): State = state.copy(
        pickedAt = now,
        rejectedRain = if (group == WeatherGroup.RAIN) state.rainStart else state.rejectedRain,
        rejectedSnow = if (group == WeatherGroup.SNOW) state.snowStart else state.rejectedSnow
    )

    /** Süren yağış, yağarken başka stil seçilen yağış mı? */
    fun isRejected(state: State, group: WeatherGroup?): Boolean = when (group) {
        WeatherGroup.RAIN -> state.rejectedRain != 0L && state.rejectedRain == state.rainStart
        WeatherGroup.SNOW -> state.rejectedSnow != 0L && state.rejectedSnow == state.snowStart
        else -> false
    }

    /**
     * Elle seçimin süresi doldu mu? [newStyle]: şu anki havanın atanmış stili var mı.
     * [dayBoundary]: son gündüz/akşam dönüşü (gündüz/akşam kapalıysa 0).
     */
    fun expire(state: State, group: WeatherGroup?, newStyle: Boolean, dayBoundary: Long): State {
        if (!state.held) return state
        val precipitation = group == WeatherGroup.RAIN || group == WeatherGroup.SNOW
        val newEvent = precipitation && newStyle && !isRejected(state, group)
        return if (newEvent || dayBoundary > state.pickedAt) state.copy(pickedAt = 0) else state
    }
}
