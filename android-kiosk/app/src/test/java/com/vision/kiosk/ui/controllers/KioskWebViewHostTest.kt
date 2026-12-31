package com.vision.kiosk.ui.controllers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KioskWebViewHostTest {

    @Test
    fun buildColorSchemeScript_darkModeInjectsNightStyleWithExpectedBackground() {
        val appsScript = KioskWebViewHost.buildColorSchemeScript(
            darkEnabled = true,
            darkBackgroundHex = "#09090b"
        )
        assertEquals(
            "(function(){try{var d=document.documentElement;d.style.colorScheme='dark';if(!document.getElementById('__vision_night')){var s=document.createElement('style');s.id='__vision_night';s.textContent='html,body{background:#09090b!important;color-scheme:dark!important;}';document.head.appendChild(s);}}catch(e){}})();",
            appsScript
        )

        val hermesScript = KioskWebViewHost.buildColorSchemeScript(
            darkEnabled = true,
            darkBackgroundHex = "#000"
        )
        assertEquals(
            "(function(){try{var d=document.documentElement;d.style.colorScheme='dark';if(!document.getElementById('__vision_night')){var s=document.createElement('style');s.id='__vision_night';s.textContent='html,body{background:#000!important;color-scheme:dark!important;}';document.head.appendChild(s);}}catch(e){}})();",
            hermesScript
        )
    }

    @Test
    fun buildColorSchemeScript_lightModeRemovesNightStyleAndResetsColorScheme() {
        val expected =
            "(function(){try{var s=document.getElementById('__vision_night');if(s)s.remove();document.documentElement.style.colorScheme='';}catch(e){}})();"
        assertEquals(
            expected,
            KioskWebViewHost.buildColorSchemeScript(darkEnabled = false, darkBackgroundHex = "#09090b")
        )
        assertEquals(
            expected,
            KioskWebViewHost.buildColorSchemeScript(darkEnabled = false, darkBackgroundHex = "#000")
        )
    }

    @Test
    fun backButtonAlpha_matchesEnabledAndDisabledStates() {
        assertEquals(1.0f, KioskWebViewHost.backButtonAlpha(canGoBack = true), 0.0f)
        assertEquals(0.45f, KioskWebViewHost.backButtonAlpha(canGoBack = false), 0.0f)
    }

    @Test
    fun isProgressVisible_trueOnlyWithin1To99() {
        assertFalse(KioskWebViewHost.isProgressVisible(0))
        assertTrue(KioskWebViewHost.isProgressVisible(1))
        assertTrue(KioskWebViewHost.isProgressVisible(50))
        assertTrue(KioskWebViewHost.isProgressVisible(99))
        assertFalse(KioskWebViewHost.isProgressVisible(100))
    }

    @Test
    fun isServerHttpError_trueFor500AndAboveOnly() {
        assertFalse(KioskWebViewHost.isServerHttpError(200))
        assertFalse(KioskWebViewHost.isServerHttpError(404))
        assertFalse(KioskWebViewHost.isServerHttpError(499))
        assertTrue(KioskWebViewHost.isServerHttpError(500))
        assertTrue(KioskWebViewHost.isServerHttpError(503))
    }

    @Test
    fun shouldLoadFallbackUrl_triggersOnBlankAboutBlankOrChangedTarget() {
        assertTrue(
            KioskWebViewHost.shouldLoadFallbackUrl(
                currentUrl = null,
                loadedUrl = "http://192.168.1.10:9119",
                targetUrl = "http://192.168.1.10:9119"
            )
        )
        assertTrue(
            KioskWebViewHost.shouldLoadFallbackUrl(
                currentUrl = "   ",
                loadedUrl = "http://192.168.1.10:9119",
                targetUrl = "http://192.168.1.10:9119"
            )
        )
        assertTrue(
            KioskWebViewHost.shouldLoadFallbackUrl(
                currentUrl = "about:blank",
                loadedUrl = "http://192.168.1.10:9119",
                targetUrl = "http://192.168.1.10:9119"
            )
        )
        assertTrue(
            KioskWebViewHost.shouldLoadFallbackUrl(
                currentUrl = "http://192.168.1.10:9119/chat",
                loadedUrl = "http://192.168.1.10:9119",
                targetUrl = "http://192.168.1.20:9119"
            )
        )
        assertFalse(
            KioskWebViewHost.shouldLoadFallbackUrl(
                currentUrl = "http://192.168.1.10:9119/chat",
                loadedUrl = "http://192.168.1.10:9119",
                targetUrl = "http://192.168.1.10:9119"
            )
        )
    }
}
