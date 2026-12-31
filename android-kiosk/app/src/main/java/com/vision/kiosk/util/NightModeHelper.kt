package com.vision.kiosk.util

/**
 * Gece karartma mantığı. Saf Kotlin — Android framework bağımlılığı YOK,
 * bu yüzden JVM birim testleriyle doğrudan test edilebilir.
 *
 * Tüm saatler "günün dakikası" cinsindendir (00:00 = 0, 23:59 = 1439).
 */
object NightModeHelper {

    /** Pencere parlaklığı (0–1). Daha düşüğünde Tab A9'da kehribar yazı okunmuyor. */
    const val NIGHT_BRIGHTNESS = 0.15f
    const val ECO_BRIGHTNESS = 0.20f

    enum class ManualOverride { NONE, FORCE_ON, FORCE_OFF }

    data class NightState(
        val isActive: Boolean,
        val inScheduleWindow: Boolean,
        val manualOverride: ManualOverride
    )

    /**
     * `start == end` -> her zaman `false`.
     * Normal aralık (`start < end`): `now in start until end`.
     * Gece yarısını aşan aralık (`start > end`): `now >= start || now < end`.
     */
    fun isTimeInWindow(nowMinutes: Int, startMinutes: Int, endMinutes: Int): Boolean {
        if (startMinutes == endMinutes) return false
        return if (startMinutes < endMinutes) {
            nowMinutes in startMinutes until endMinutes
        } else {
            nowMinutes >= startMinutes || nowMinutes < endMinutes
        }
    }

    fun evaluate(
        scheduleEnabled: Boolean,
        startMinutes: Int,
        endMinutes: Int,
        nowMinutes: Int,
        manualOverride: ManualOverride
    ): NightState {
        val inWindow = isTimeInWindow(nowMinutes, startMinutes, endMinutes)
        val active = when (manualOverride) {
            ManualOverride.FORCE_ON -> true
            ManualOverride.FORCE_OFF -> false
            ManualOverride.NONE -> scheduleEnabled && inWindow
        }
        return NightState(isActive = active, inScheduleWindow = inWindow, manualOverride = manualOverride)
    }

    /**
     * Tek dokunuşluk manuel anahtarın bir sonraki değeri:
     * - Aktifken: pencere içindeyse `FORCE_OFF`, değilse `NONE`.
     * - Kapalıyken: pencere içindeyse `NONE`, değilse `FORCE_ON`.
     */
    fun toggleManual(current: NightState): ManualOverride = when {
        current.isActive ->
            if (current.inScheduleWindow) ManualOverride.FORCE_OFF else ManualOverride.NONE
        else ->
            if (current.inScheduleWindow) ManualOverride.NONE else ManualOverride.FORCE_ON
    }

    /**
     * Pencere geçişlerinde override'ı temizler:
     * - Pencereye yeni girildiyse (`!prev && curr`) `FORCE_ON` -> `NONE`.
     * - Pencereden çıkıldıysa (`prev && !curr`) `FORCE_OFF` -> `NONE`.
     */
    fun reconcileOverrideOnWindowTransition(
        previousInWindow: Boolean,
        currentInWindow: Boolean,
        override: ManualOverride
    ): ManualOverride = when {
        !previousInWindow && currentInWindow && override == ManualOverride.FORCE_ON ->
            ManualOverride.NONE
        previousInWindow && !currentInWindow && override == ManualOverride.FORCE_OFF ->
            ManualOverride.NONE
        else -> override
    }

    /** Dakikayı `"HH:mm"` biçimine çevirir (0..1439 dışı değerleri kırpar). */
    fun formatMinutes(minutes: Int): String {
        val m = minutes.coerceIn(0, 1439)
        return "%02d:%02d".format(m / 60, m % 60)
    }
}
