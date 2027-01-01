package com.vision.kiosk.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * `UiKit` ortak Kotlin yardımcılarının alt sınır kurallarını ve beş programatik UI dosyası ile
 * hedeflenen XML bileşenlerindeki standart uyumunu doğrular.
 */
class UiKitTest {

    private fun mainDir(): File {
        val candidates = listOf(
            File("src/main"),
            File("app/src/main")
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("Android src/main directory not found from ${File(".").absolutePath}")
    }

    @Test
    fun enforceMinTouchTargetDpClampsBelow48AndPreservesLargerValues() {
        assertEquals(48, UiKit.MIN_TOUCH_TARGET_DP)
        assertEquals(48, UiKit.enforceMinTouchTargetDp(0))
        assertEquals(48, UiKit.enforceMinTouchTargetDp(36))
        assertEquals(48, UiKit.enforceMinTouchTargetDp(46))
        assertEquals(48, UiKit.enforceMinTouchTargetDp(48))
        assertEquals(52, UiKit.enforceMinTouchTargetDp(52))
        assertEquals(180, UiKit.enforceMinTouchTargetDp(180))
    }

    @Test
    fun enforceMinTextSizeSpClampsBelow12AndPreservesLargerValues() {
        assertEquals(12f, UiKit.MIN_TEXT_SIZE_SP, 0.001f)
        assertEquals(12f, UiKit.enforceMinTextSizeSp(8f), 0.001f)
        assertEquals(12f, UiKit.enforceMinTextSizeSp(10f), 0.001f)
        assertEquals(12f, UiKit.enforceMinTextSizeSp(11f), 0.001f)
        assertEquals(12f, UiKit.enforceMinTextSizeSp(12f), 0.001f)
        assertEquals(14f, UiKit.enforceMinTextSizeSp(14f), 0.001f)
        assertEquals(16f, UiKit.enforceMinTextSizeSp(16f), 0.001f)
    }

    @Test
    fun allFiveProgrammaticUiFilesUseSharedUiKitInteractiveHelpers() {
        val javaRoot = File(mainDir(), "java/com/vision/kiosk")
        val targetFiles = listOf(
            "ui/controllers/MarketWidgetController.kt",
            "SettingsActivity.kt",
            "ui/LocationPicker.kt",
            "ui/ThemePreview.kt",
            "ui/controllers/AiAgentsPane.kt"
        )

        for (relPath in targetFiles) {
            val file = File(javaRoot, relPath)
            assertTrue("Missing source file: $relPath", file.isFile)
            val content = file.readText()
            assertTrue(
                "$relPath must use applyInteractiveControl",
                content.contains("applyInteractiveControl(")
            )
            assertFalse(
                "$relPath should not use sub-12sp literal text sizes",
                Regex("""(?:textSize\s*=\s*|applyMinTextSize\(\s*)(?:10|11)(?:\.0)?f""").containsMatchIn(content)
            )
        }
    }

    @Test
    fun aiAgentsPaneUsesDynamicHeightOutlineClippingAnd12spPcName() {
        val file = File(mainDir(), "java/com/vision/kiosk/ui/controllers/AiAgentsPane.kt")
        val content = file.readText()

        assertTrue(content.contains("clipToBackgroundOutline = true"))
        assertTrue(content.contains("minHeightDp = TILE_HEIGHT_DP"))
        assertFalse(
            "AiAgentsPane should not lock tile height to fixed dp(TILE_HEIGHT_DP)",
            content.contains("LayoutParams(dp(TILE_DP), dp(TILE_HEIGHT_DP))")
        )
        assertFalse(
            "AiAgentsPane title should not use 0dp vertical weight",
            content.contains("LayoutParams(MATCH, 0, 1f)")
        )
        assertTrue(content.contains("text(agent.pcName, 12f"))
    }

    @Test
    fun xmlNotificationDismissAndMetricAlertBadgeMeetStandards() {
        val notifXml = File(mainDir(), "res/layout/item_notification.xml").readText()
        assertTrue(notifXml.contains("""style="@style/VisionInteractiveBorderless""""))
        assertTrue(notifXml.contains("""android:layout_width="48dp""""))
        assertTrue(notifXml.contains("""android:layout_height="48dp""""))

        val metricXml = File(mainDir(), "res/layout/item_monitor_metric.xml").readText()
        assertTrue(metricXml.contains("""android:textAppearance="@style/TextAppearance.Vision.Caption""""))
        assertFalse(metricXml.contains("""android:textSize="10sp""""))
    }
}
