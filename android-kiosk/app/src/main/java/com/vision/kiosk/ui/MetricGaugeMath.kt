package com.vision.kiosk.ui

/**
 * Enstrüman çubuğu (gauge) matematiği — saf Kotlin, Android bağımlılığı yok,
 * bu yüzden JVM birim testleriyle doğrudan test edilir.
 *
 * `MetricGaugeView` bu nesneyi `onDraw` içinde kullanır; kendisi bellek
 * ayırmaz.
 */
object MetricGaugeMath {

    /** Eşik seviyesi: dolgu rengi bu seviyeye göre seçilir. */
    enum class GaugeLevel { NORMAL, WARNING, CRITICAL }

    /**
     * `value`'yu `[min, max]` aralığına göre `0f..1f` kesrine eşler.
     *
     * - `max <= min` (bozuk aralık): `value >= max` ise `1f`, değilse `0f`.
     * - NaN girişi `0f`'e düşer; ±sonsuz değerler uç kesirlere kırpılır.
     * - Sonuç her zaman `0f..1f` aralığındadır.
     */
    fun fraction(value: Double, min: Double, max: Double): Float {
        if (max <= min) return if (value >= max) 1f else 0f
        val f = ((value - min) / (max - min)).toFloat()
        return if (f.isNaN()) 0f else f.coerceIn(0f, 1f)
    }

    /**
     * Kesri eşiklere göre seviyelendirir: `fraction >= dangerAt` -> CRITICAL,
     * `fraction >= warnAt` -> WARNING, aksi halde NORMAL.
     *
     * `fraction` `0f..1f`'e kırpılır; eşikler olduğu gibi karşılaştırılır —
     * `0..1` dışı bir eşik (örn. devre dışı bırakmak için `2f`) asla
     * tetiklenmez.
     */
    fun level(fraction: Float, warnAt: Float, dangerAt: Float): GaugeLevel {
        val f = fraction.coerceIn(0f, 1f)
        return when {
            f >= dangerAt -> GaugeLevel.CRITICAL
            f >= warnAt -> GaugeLevel.WARNING
            else -> GaugeLevel.NORMAL
        }
    }
}
