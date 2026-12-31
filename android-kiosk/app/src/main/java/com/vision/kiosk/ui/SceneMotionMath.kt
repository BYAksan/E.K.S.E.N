package com.vision.kiosk.ui

/**
 * [SceneView] kare hızı sınırlaması ve [SceneMotion] önceden hesaplanmış tabloları.
 * Saf Kotlin'dir; Android bağımlılığı olmadan doğrudan birim testle doğrulanır.
 */
object SceneMotionMath {

    const val DESIGN_WIDTH = 1006f
    const val DESIGN_HEIGHT = 601f

    /** Yaklaşık 30 fps hedefleyen kare aralığı (ms). */
    const val FRAME_INTERVAL_MS = 33L

    const val AURORA_START_X = -20f
    const val AURORA_END_X = 1010f
    const val AURORA_STEP_X = 36f
    const val AURORA_COLUMN_WIDTH = 72f
    const val AURORA_BAND_COUNT = 3
    const val AURORA_BUFFER_WIDTH = 252
    const val AURORA_BUFFER_HEIGHT = 150

    /** Camdan süzülen iri yağmur damlalarının sabit parametreleri. */
    data class WindowDrop(val x: Float, val phase: Float, val length: Float)

    val WINDOW_DROPS: Array<WindowDrop> = arrayOf(
        WindowDrop(300f, 0.1f, 120f),
        WindowDrop(760f, 0.6f, 170f)
    )

    /**
     * Kutup ışığı sütunlarının önceden hesaplanmış x konumları ve trigonometri oranları.
     * İlkel [FloatArray] kullanımı kare başına kutulama ve bölme yükünü kaldırır.
     */
    class AuroraSamples(
        val xs: FloatArray,
        val xDiv150: FloatArray,
        val xDiv57: FloatArray,
        val xDiv41: FloatArray
    ) {
        val count: Int get() = xs.size
    }

    val auroraSamples: AuroraSamples = buildAuroraSamples()

    private fun buildAuroraSamples(): AuroraSamples {
        var count = 0
        var x = AURORA_START_X
        while (x < AURORA_END_X) {
            count++
            x += AURORA_STEP_X
        }
        val xs = FloatArray(count)
        val xDiv150 = FloatArray(count)
        val xDiv57 = FloatArray(count)
        val xDiv41 = FloatArray(count)
        x = AURORA_START_X
        for (i in 0 until count) {
            xs[i] = x
            xDiv150[i] = x / 150f
            xDiv57[i] = x / 57f
            xDiv41[i] = x / 41f
            x += AURORA_STEP_X
        }
        return AuroraSamples(xs, xDiv150, xDiv57, xDiv41)
    }
}

/**
 * Animasyon karelerini en az [frameIntervalMs] aralıkla planlar.
 * Dışarıdan erken gelen invalidate() çağrıları sıradaki hedef zamanı öne çekmez.
 */
class SceneFramePacer(private val frameIntervalMs: Long = SceneMotionMath.FRAME_INTERVAL_MS) {

    private var nextFrameUptimeMs: Long = 0L

    fun delayUntilNextFrame(nowUptimeMs: Long): Long {
        if (nextFrameUptimeMs > nowUptimeMs) {
            return nextFrameUptimeMs - nowUptimeMs
        }
        nextFrameUptimeMs = nowUptimeMs + frameIntervalMs
        return frameIntervalMs
    }

    fun reset() {
        nextFrameUptimeMs = 0L
    }
}
