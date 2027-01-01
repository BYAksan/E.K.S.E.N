package com.vision.kiosk.ui

import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import com.vision.kiosk.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class SideRailAccessibilityPolicyTest {

    companion object {
        private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
    }

    private fun resDir(): File {
        val candidates = listOf(
            File("src/main/res"),
            File("app/src/main/res")
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("Android res directory not found from ${File(".").absolutePath}")
    }

    private fun parseXml(file: File): Element {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
        }
        return factory.newDocumentBuilder().parse(file).documentElement
    }

    private fun allElements(root: Element): List<Element> {
        val out = mutableListOf<Element>()
        fun visit(el: Element) {
            out.add(el)
            val children = el.childNodes
            for (i in 0 until children.length) {
                val n = children.item(i)
                if (n is Element) visit(n)
            }
        }
        visit(root)
        return out
    }

    // ---------- Modal state isolation ----------

    @Test
    fun modalState_openRailHidesAndBlocksContentFrameAndEnablesScrim() {
        val open = SideRailAccessibilityPolicy.modalStateFor(isRailOpen = true)

        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, open.contentImportantForAccessibility)
        assertEquals(ViewGroup.FOCUS_BLOCK_DESCENDANTS, open.contentDescendantFocusability)
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO, open.railImportantForAccessibility)
        assertEquals(ViewGroup.FOCUS_AFTER_DESCENDANTS, open.railDescendantFocusability)
        assertTrue(open.railInteractive)
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_YES, open.scrimImportantForAccessibility)
        assertTrue(open.scrimInteractive)
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, open.handleImportantForAccessibility)
        assertFalse(open.handleInteractive)
    }

    @Test
    fun modalState_closedRailRestoresContentFrameAndDisablesScrim() {
        val closed = SideRailAccessibilityPolicy.modalStateFor(isRailOpen = false)

        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO, closed.contentImportantForAccessibility)
        assertEquals(ViewGroup.FOCUS_AFTER_DESCENDANTS, closed.contentDescendantFocusability)
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, closed.railImportantForAccessibility)
        assertEquals(ViewGroup.FOCUS_BLOCK_DESCENDANTS, closed.railDescendantFocusability)
        assertFalse(closed.railInteractive)
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, closed.scrimImportantForAccessibility)
        assertFalse(closed.scrimInteractive)
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO, closed.handleImportantForAccessibility)
        assertTrue(closed.handleInteractive)
    }

    // ---------- Auto-hide policy ----------

    @Test
    fun autoHide_pausesWhenTouchExplorationEnabled() {
        assertNull(
            SideRailAccessibilityPolicy.resolveAutoHideDelayMs(
                baseTimeoutMs = MainActivity.TOP_BAR_AUTO_HIDE_MS,
                touchExplorationEnabled = true,
                recommendedTimeoutMs = 15_000L
            )
        )
        assertNull(
            SideRailAccessibilityPolicy.resolveAutoHideDelayMs(
                baseTimeoutMs = MainActivity.TOP_BAR_AUTO_HIDE_MS,
                touchExplorationEnabled = true,
                recommendedTimeoutMs = null
            )
        )
    }

    @Test
    fun autoHide_usesBaseTimeoutWhenNoRecommendedTimeout() {
        assertEquals(
            MainActivity.TOP_BAR_AUTO_HIDE_MS,
            SideRailAccessibilityPolicy.resolveAutoHideDelayMs(
                baseTimeoutMs = MainActivity.TOP_BAR_AUTO_HIDE_MS,
                touchExplorationEnabled = false,
                recommendedTimeoutMs = null
            )
        )
    }

    @Test
    fun autoHide_appliesRecommendedTimeoutOnApi29PlusWithoutShrinkingBelowBase() {
        assertEquals(
            30_000L,
            SideRailAccessibilityPolicy.resolveAutoHideDelayMs(
                baseTimeoutMs = MainActivity.TOP_BAR_AUTO_HIDE_MS,
                touchExplorationEnabled = false,
                recommendedTimeoutMs = 30_000L
            )
        )
        assertEquals(
            MainActivity.TOP_BAR_AUTO_HIDE_MS,
            SideRailAccessibilityPolicy.resolveAutoHideDelayMs(
                baseTimeoutMs = MainActivity.TOP_BAR_AUTO_HIDE_MS,
                touchExplorationEnabled = false,
                recommendedTimeoutMs = 2_000L
            )
        )
    }

    // ---------- Keyboard & D-pad handling ----------

    @Test
    fun keyEvent_escapeClosesOpenRailOnce() {
        assertEquals(
            SideRailAccessibilityPolicy.OpenRailKeyAction.CLOSE_RAIL,
            SideRailAccessibilityPolicy.classifyOpenRailKeyEvent(
                isRailOpen = true,
                keyCode = KeyEvent.KEYCODE_ESCAPE,
                action = KeyEvent.ACTION_DOWN,
                repeatCount = 0
            )
        )
        assertEquals(
            SideRailAccessibilityPolicy.OpenRailKeyAction.CONSUME_ONLY,
            SideRailAccessibilityPolicy.classifyOpenRailKeyEvent(
                isRailOpen = true,
                keyCode = KeyEvent.KEYCODE_ESCAPE,
                action = KeyEvent.ACTION_DOWN,
                repeatCount = 1
            )
        )
        assertEquals(
            SideRailAccessibilityPolicy.OpenRailKeyAction.NONE,
            SideRailAccessibilityPolicy.classifyOpenRailKeyEvent(
                isRailOpen = false,
                keyCode = KeyEvent.KEYCODE_ESCAPE,
                action = KeyEvent.ACTION_DOWN
            )
        )
    }

    @Test
    fun keyEvent_navigationKeysRefreshAutoHideWhileRailOpen() {
        val navKeys = listOf(
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_TAB,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_SPACE
        )
        for (key in navKeys) {
            assertEquals(
                "Expected REFRESH_AUTO_HIDE for keyCode=$key",
                SideRailAccessibilityPolicy.OpenRailKeyAction.REFRESH_AUTO_HIDE,
                SideRailAccessibilityPolicy.classifyOpenRailKeyEvent(
                    isRailOpen = true,
                    keyCode = key,
                    action = KeyEvent.ACTION_DOWN
                )
            )
            assertEquals(
                "Expected NONE on ACTION_UP for keyCode=$key",
                SideRailAccessibilityPolicy.OpenRailKeyAction.NONE,
                SideRailAccessibilityPolicy.classifyOpenRailKeyEvent(
                    isRailOpen = true,
                    keyCode = key,
                    action = KeyEvent.ACTION_UP
                )
            )
            assertEquals(
                "Expected NONE when rail closed for keyCode=$key",
                SideRailAccessibilityPolicy.OpenRailKeyAction.NONE,
                SideRailAccessibilityPolicy.classifyOpenRailKeyEvent(
                    isRailOpen = false,
                    keyCode = key,
                    action = KeyEvent.ACTION_DOWN
                )
            )
        }
    }

    // ---------- Focus restoration ----------

    @Test
    fun focusRestoration_requiresAttachedAndShownPreviousView() {
        assertTrue(
            SideRailAccessibilityPolicy.shouldRestorePreviousFocus(
                hasPreviousFocus = true,
                isAttachedToWindow = true,
                isShown = true
            )
        )
        assertFalse(
            SideRailAccessibilityPolicy.shouldRestorePreviousFocus(
                hasPreviousFocus = false,
                isAttachedToWindow = true,
                isShown = true
            )
        )
        assertFalse(
            SideRailAccessibilityPolicy.shouldRestorePreviousFocus(
                hasPreviousFocus = true,
                isAttachedToWindow = false,
                isShown = true
            )
        )
        assertFalse(
            SideRailAccessibilityPolicy.shouldRestorePreviousFocus(
                hasPreviousFocus = true,
                isAttachedToWindow = true,
                isShown = false
            )
        )
    }

    // ---------- Static XML & string checks ----------

    @Test
    fun railScrimIsFocusableInActivityMainLayoutAndPaneTitleStringExists() {
        val mainLayout = File(resDir(), "layout/activity_main.xml")
        val scrim = allElements(parseXml(mainLayout)).firstOrNull {
            it.getAttributeNS(ANDROID_NS, "id").endsWith("/railScrim")
        } ?: error("railScrim not found in activity_main.xml")

        assertEquals("true", scrim.getAttributeNS(ANDROID_NS, "clickable"))
        assertEquals("true", scrim.getAttributeNS(ANDROID_NS, "focusable"))
        assertEquals("@string/rail_close_cd", scrim.getAttributeNS(ANDROID_NS, "contentDescription"))

        val stringsFile = File(resDir(), "values/strings.xml")
        val paneTitle = allElements(parseXml(stringsFile))
            .firstOrNull { it.tagName == "string" && it.getAttribute("name") == "rail_pane_title" }
            ?.textContent
            ?.trim()
        assertFalse("rail_pane_title string should be defined and non-blank", paneTitle.isNullOrBlank())
    }
}
