package com.vision.kiosk.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class SceneMotionMathTest {

    @Test
    fun framePacer_enforces30FpsMinimumDelay() {
        val pacer = SceneFramePacer()
        assertEquals(33L, pacer.delayUntilNextFrame(1_000L))
        assertEquals(33L, pacer.delayUntilNextFrame(1_033L))
        assertEquals(33L, pacer.delayUntilNextFrame(1_150L))
    }

    @Test
    fun framePacer_earlyInvalidateDoesNotShortenFrameInterval() {
        val pacer = SceneFramePacer()
        // İlk kare t=1000'de çizildi, sıradaki hedef t=1033.
        assertEquals(33L, pacer.delayUntilNextFrame(1_000L))
        // Dışarıdan erken invalidate() t=1010'da gelirse hedef t=1033 korunur (kalan 23 ms).
        assertEquals(23L, pacer.delayUntilNextFrame(1_010L))
        // Bir başka erken invalidate() t=1025'te gelirse hedef yine t=1033'tür (kalan 8 ms).
        assertEquals(8L, pacer.delayUntilNextFrame(1_025L))
        // Hedef zamana ulaşılınca yeni 33 ms aralık planlanır.
        assertEquals(33L, pacer.delayUntilNextFrame(1_033L))
    }

    @Test
    fun framePacer_resetClearsPendingSchedule() {
        val pacer = SceneFramePacer()
        assertEquals(33L, pacer.delayUntilNextFrame(1_000L))
        pacer.reset()
        assertEquals(33L, pacer.delayUntilNextFrame(1_010L))
    }

    @Test
    fun rainWindowDrops_arePreallocatedAndUnchanged() {
        val drops = SceneMotionMath.WINDOW_DROPS
        assertSame(drops, SceneMotionMath.WINDOW_DROPS)
        assertEquals(2, drops.size)
        assertEquals(SceneMotionMath.WindowDrop(300f, 0.1f, 120f), drops[0])
        assertEquals(SceneMotionMath.WindowDrop(760f, 0.6f, 170f), drops[1])
    }

    @Test
    fun auroraSamples_halveIterationsWhilePreservingHalfOverlap() {
        val samples = SceneMotionMath.auroraSamples
        assertEquals(29, samples.count)
        assertEquals(29 * SceneMotionMath.AURORA_BAND_COUNT * 3, 261)
        assertEquals(36f, SceneMotionMath.AURORA_STEP_X, 0f)
        assertEquals(72f, SceneMotionMath.AURORA_COLUMN_WIDTH, 0f)
        assertEquals(-20f, samples.xs.first(), 0f)
        assertEquals(988f, samples.xs.last(), 0f)
        assertEquals(252, SceneMotionMath.AURORA_BUFFER_WIDTH)
        assertEquals(150, SceneMotionMath.AURORA_BUFFER_HEIGHT)

        for (i in 0 until samples.count) {
            val expectedX = -20f + i * 36f
            assertEquals(expectedX, samples.xs[i], 0.0001f)
            assertEquals(expectedX / 150f, samples.xDiv150[i], 0.0001f)
            assertEquals(expectedX / 57f, samples.xDiv57[i], 0.0001f)
            assertEquals(expectedX / 41f, samples.xDiv41[i], 0.0001f)
        }
    }
}
