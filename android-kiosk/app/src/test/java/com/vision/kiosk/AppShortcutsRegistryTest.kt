package com.vision.kiosk

import com.vision.kiosk.data.AppShortcutsRegistry
import com.vision.kiosk.data.HomelabJsonParser
import com.vision.kiosk.model.AppShortcut
import com.vision.kiosk.model.HomelabState
import com.vision.kiosk.model.ServiceItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppShortcutsRegistryTest {

    @Test
    fun buildShortcuts_hasNoStaticHomelabCardsByDefault() {
        val list = AppShortcutsRegistry.buildShortcuts()
        val byId = list.associateBy { it.id }

        assertEquals(2, list.size)
        assertEquals("http://${AppShortcutsRegistry.DEFAULT_LOW_LEVEL_HOST}:8096", byId["jellyfin"]?.url)
        assertEquals("https://m.youtube.com", byId["youtube"]?.url)
        assertNull(byId["seerr"])
        assertNull(byId["onyx"])
        assertNull(byId["casaos"])
        assertNull(byId["transmission"])
        assertNull(byId["radarr"])
        assertNull(byId["sonarr"])
        assertNull(byId["bazarr"])
        assertNull(byId["prowlarr"])
    }

    @Test
    fun lowLevelProbeCandidates_returnsEmptyOnBlankAndAllCandidatesWhenHostSet() {
        assertTrue(AppShortcutsRegistry.lowLevelProbeCandidates("").isEmpty())
        assertTrue(AppShortcutsRegistry.lowLevelProbeCandidates("   ").isEmpty())

        val candidates = AppShortcutsRegistry.lowLevelProbeCandidates("http://10.0.0.55/extra")
        val byId = candidates.associateBy { it.id }
        assertEquals(8, candidates.size)
        assertEquals("http://10.0.0.55:5055", byId["seerr"]?.url)
        assertEquals("http://10.0.0.55:5100", byId["onyx"]?.url)
        assertEquals("http://10.0.0.55/", byId["casaos"]?.url)
        assertEquals("http://10.0.0.55:9091", byId["transmission"]?.url)
        assertEquals("http://10.0.0.55:7878", byId["radarr"]?.url)
        assertEquals("http://10.0.0.55:8989", byId["sonarr"]?.url)
        assertEquals("http://10.0.0.55:6767", byId["bazarr"]?.url)
        assertEquals("http://10.0.0.55:9696", byId["prowlarr"]?.url)
    }

    @Test
    fun fromHomelabState_andMerge_deduplicateAndFilterUnsafeUrls() {
        val state = HomelabState(
            timestamp = "2026-12-26T12:00:00Z",
            host = null,
            services = listOf(
                ServiceItem(name = "Grafana", status = "running", url = "http://192.168.1.10:3000", subtitle = "Metrikler"),
                ServiceItem(name = "DupSeerr", status = "running", url = "http://192.168.1.20:5055/"),
                ServiceItem(name = "Unsafe", status = "running", url = "javascript:alert(1)"),
                ServiceItem(name = "NoUrl", status = "running")
            ),
            actions = emptyList(),
            todos = emptyList(),
            apps = listOf(
                AppShortcut(
                    id = "seerr_api",
                    title = "Seerr (API)",
                    subtitle = "İstek Paneli",
                    url = "http://192.168.1.20:5055",
                    category = AppShortcutsRegistry.CATEGORY_HOMELAB
                ),
                AppShortcut(
                    id = "bad",
                    title = "Bad",
                    subtitle = "",
                    url = "file:///etc/passwd",
                    category = AppShortcutsRegistry.CATEGORY_HOMELAB
                )
            )
        )
        val fromApi = AppShortcutsRegistry.fromHomelabState(state)
        assertEquals(listOf("seerr_api", "svc_grafana"), fromApi.map { it.id })

        val probed = AppShortcutsRegistry.lowLevelProbeCandidates("192.168.1.20")
            .filter { it.id in setOf("seerr", "onyx") }
        val merged = AppShortcutsRegistry.mergeDynamicHomelabApps(fromApi, probed)
        assertEquals(listOf("seerr_api", "svc_grafana", "onyx"), merged.map { it.id })
        assertTrue(AppShortcutsRegistry.fromHomelabState(null).isEmpty())
    }

    @Test
    fun homelabJsonParser_parsesDynamicAppsAndServiceUrls() {
        val json = """
            {
              "timestamp": "2026-12-26T12:00:00Z",
              "host": {"cpu_percent": 12.5, "ram_used_mb": 1000, "ram_total_mb": 4000, "temp_c": 42.0, "disk_used_percent": 30.0, "uptime_hours": 10},
              "services": [
                {"name": "AdGuard", "status": "running", "url": "http://192.168.1.10:3001", "subtitle": "DNS", "icon_key": "web"},
                {"name": "BadSvc", "status": "running", "url": "javascript:alert(1)"}
              ],
              "actions": [],
              "todos": [],
              "apps": [
                {"id": "onyx", "title": "Onyx", "subtitle": "Panel", "url": "http://192.168.1.20:5100", "icon_key": "onyx"},
                {"id": "bad", "title": "Evil", "url": "file:///tmp/x"}
              ]
            }
        """.trimIndent()
        val state = HomelabJsonParser.parseState(json)
        assertEquals("http://192.168.1.10:3001", state.services[0].url)
        assertEquals("DNS", state.services[0].subtitle)
        assertNull(state.services[1].url)
        assertEquals(1, state.apps.size)
        assertEquals("onyx", state.apps[0].id)
        assertEquals("http://192.168.1.20:5100", state.apps[0].url)
    }

    @Test
    fun buildShortcuts_normalizesCustomHostAndStripsSchemeOrPath() {
        val list = AppShortcutsRegistry.buildShortcuts("  http://10.0.0.55/extra/path  ")
        val byId = list.associateBy { it.id }

        assertEquals("http://10.0.0.55:8096", byId["jellyfin"]?.url)
        assertEquals("https://m.youtube.com", byId["youtube"]?.url)
        assertEquals(2, list.size)
    }

    @Test
    fun normalizeHost_fallsBackToDefaultOnBlank() {
        assertEquals(AppShortcutsRegistry.DEFAULT_LOW_LEVEL_HOST, AppShortcutsRegistry.normalizeHost(""))
        assertEquals(AppShortcutsRegistry.DEFAULT_LOW_LEVEL_HOST, AppShortcutsRegistry.normalizeHost("   "))
        assertEquals(AppShortcutsRegistry.DEFAULT_LOW_LEVEL_HOST, AppShortcutsRegistry.normalizeHost("https:///"))
    }

    @Test
    fun resolveNativePackage_respectsOpenSourcePriorityOrder() {
        val list = AppShortcutsRegistry.buildShortcuts()
        val yt = list.first { it.id == "youtube" }
        val jf = list.first { it.id == "jellyfin" }

        assertEquals(
            listOf(
                "com.liskovsoft.smarttubetv.beta",
                "com.liskovsoft.smarttubetv",
                "InfinityLoop1309.NewPipeEnhanced",
                "org.schabi.newpipe",
                "com.github.libretube",
                "com.google.android.youtube"
            ),
            yt.nativePackages
        )

        // NewPipe preferred over official YouTube
        val installedYt = setOf("com.google.android.youtube", "org.schabi.newpipe")
        assertEquals("org.schabi.newpipe", AppShortcutsRegistry.resolveNativePackage(yt) { it in installedYt })

        // SmartTube preferred over NewPipe
        val installedSmart = setOf("org.schabi.newpipe", "com.liskovsoft.smarttubetv")
        assertEquals(
            "com.liskovsoft.smarttubetv",
            AppShortcutsRegistry.resolveNativePackage(yt) { it in installedSmart }
        )

        // Official Jellyfin preferred over Findroid
        assertEquals(
            "org.jellyfin.mobile",
            AppShortcutsRegistry.resolveNativePackage(jf) {
                it in setOf("dev.jdtech.jellyfin", "org.jellyfin.mobile")
            }
        )
        assertEquals(
            "dev.jdtech.jellyfin",
            AppShortcutsRegistry.resolveNativePackage(jf) { it == "dev.jdtech.jellyfin" }
        )
        assertNull(AppShortcutsRegistry.resolveNativePackage(jf) { false })
    }

    @Test
    fun customShortcuts_parsesValidUrlsAndRejectsUnsafeSchemes() {
        val json = """
            [
              {"id":"grafana","title":"Grafana","subtitle":"Metrikler","url":"http://192.168.1.10:3000","category":"homelab"},
              {"id":"bad_js","title":"Evil","url":"javascript:alert(1)"},
              {"id":"bad_file","title":"File","url":"file:///etc/passwd"},
              {"id":"dup","title":"Jellyfin Dup","url":"http://example.com"},
              {"id":"jellyfin","title":"Override Attempt","url":"http://evil.example"}
            ]
        """.trimIndent()
        val list = AppShortcutsRegistry.buildShortcuts(customShortcutsJson = json)
        val byId = list.associateBy { it.id }

        assertNotNull(byId["grafana"])
        assertEquals("http://192.168.1.10:3000", byId["grafana"]?.url)
        assertNull(byId["bad_js"])
        assertNull(byId["bad_file"])
        // Built-in id must not be overridden
        assertEquals("http://${AppShortcutsRegistry.DEFAULT_LOW_LEVEL_HOST}:8096", byId["jellyfin"]?.url)
    }

    @Test
    fun parseCustomShortcuts_handlesMalformedJsonGracefully() {
        assertTrue(AppShortcutsRegistry.parseCustomShortcuts("{not json").isEmpty())
        assertTrue(AppShortcutsRegistry.parseCustomShortcuts("").isEmpty())
    }

    @Test
    fun isAllowedUrl_acceptsOnlyHttpAndHttpsWithHost() {
        assertTrue(AppShortcutsRegistry.isAllowedUrl("http://192.168.1.20:8096"))
        assertTrue(AppShortcutsRegistry.isAllowedUrl("https://m.youtube.com/watch?v=abc"))
        assertFalse(AppShortcutsRegistry.isAllowedUrl("javascript:void(0)"))
        assertFalse(AppShortcutsRegistry.isAllowedUrl("file:///sdcard/a.html"))
        assertFalse(AppShortcutsRegistry.isAllowedUrl("content://provider/item"))
        assertFalse(AppShortcutsRegistry.isAllowedUrl("http://"))
        assertFalse(AppShortcutsRegistry.isAllowedUrl("ftp://192.168.1.20/file"))
    }
}
