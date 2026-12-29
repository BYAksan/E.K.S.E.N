package com.vision.kiosk

import android.content.pm.ActivityInfo
import com.vision.kiosk.ui.SystemUi
import org.junit.Assert.assertEquals
import org.junit.Test

class SystemUiOrientationTest {

    @Test
    fun orientationFor_normal_isLandscape() {
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, SystemUi.orientationFor(false))
    }

    @Test
    fun orientationFor_flipped_isReverseLandscape() {
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE, SystemUi.orientationFor(true))
    }
}
