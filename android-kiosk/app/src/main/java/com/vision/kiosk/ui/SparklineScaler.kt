package com.vision.kiosk.ui

/**
 * Sparkline ölçeklendirme matematiği — saf Kotlin, Android bağımlılığı yok,
 * bu yüzden JVM birim testleriyle doğrudan test edilir.
 *
 * `SparklineView` bu nesneyi `onDraw` içinde kullanır; kendisi bellek
 * ayırmaz, düz for döngüleriyle çalışır.
 */
object SparklineScaler {

    /** Çizilen en fazla veri noktası (son 30 ölçüm). */
    const val MAX_POINTS = 30

    /** 30'dan uzun listeleri sondan kırpar. */
    fun clampToMax(values: List<Float>): List<Float> =
        if (values.size <= MAX_POINTS) values
        else values.subList(values.size - MAX_POINTS, values.size)

    /**
     * Min/max aralığı. Boş listede 0..100 döner; tüm değerler eşitse
     * sıfıra bölümü önlemek için aralık ±1 genişletilir (düz çizgi ortada çıkar).
     */
    fun range(values: List<Float>): ClosedFloatingPointRange<Float> {
        if (values.isEmpty()) return 0f..100f
        var min = values[0]
        var max = values[0]
        for (v in values) {
            if (v < min) min = v
            if (v > max) max = v
        }
        if (max - min < 1e-4f) {
            val mid = (min + max) / 2f
            return (mid - 1f)..(mid + 1f)
        }
        return min..max
    }

    /** i. noktanın x koordinatı; tek noktada genişliğin ortası döner. */
    fun xAt(index: Int, count: Int, width: Float, pad: Float): Float =
        if (count <= 1) width / 2f
        else pad + index * (width - 2f * pad) / (count - 1)

    /** Değeri [min, max] aralığından [height-pad, pad] aralığına eşler (y ekseni ters). */
    fun yAt(value: Float, min: Float, max: Float, height: Float, pad: Float): Float =
        height - pad - (value - min) / (max - min) * (height - 2f * pad)
}
