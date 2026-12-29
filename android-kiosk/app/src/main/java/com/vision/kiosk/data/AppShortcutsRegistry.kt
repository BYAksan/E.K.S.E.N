package com.vision.kiosk.data

import com.vision.kiosk.BuildConfig
import com.vision.kiosk.model.AppShortcut
import com.vision.kiosk.model.HomelabState
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Uygulamalar sekmesindeki native video başlatıcılarını,
 * dinamik Homelab servis birleştirmesini ve güvenli URL doğrulamasını yöneten
 * saf Kotlin kayıt defteri. Statik Homelab kartı üretmez.
 */
object AppShortcutsRegistry {

    const val DEFAULT_LOW_LEVEL_HOST = BuildConfig.DEFAULT_APP_HOST
    const val CATEGORY_VIDEO = "video"
    const val CATEGORY_HOMELAB = "homelab"
    const val CATEGORY_CUSTOM = "custom"

    val JELLYFIN_PACKAGES: List<String> = listOf(
        "org.jellyfin.mobile",
        "dev.jdtech.jellyfin"
    )

    val YOUTUBE_PACKAGES: List<String> = listOf(
        "com.liskovsoft.smarttubetv.beta",
        "com.liskovsoft.smarttubetv",
        "InfinityLoop1309.NewPipeEnhanced",
        "org.schabi.newpipe",
        "com.github.libretube",
        "com.google.android.youtube"
    )

    /**
     * Kullanıcı girdisindeki şema/boşluk/son slash karakterlerini temizler.
     * Boş ise [DEFAULT_LOW_LEVEL_HOST] döner.
     */
    fun normalizeHost(rawHost: String): String {
        var cleaned = rawHost.trim()
        if (cleaned.startsWith("http://", ignoreCase = true)) {
            cleaned = cleaned.substring(7)
        } else if (cleaned.startsWith("https://", ignoreCase = true)) {
            cleaned = cleaned.substring(8)
        }
        cleaned = cleaned.substringBefore('/').trim()
        return cleaned.ifEmpty { DEFAULT_LOW_LEVEL_HOST }
    }

    /** Yalnızca `http://` ve `https://` şemalı, host içeren URL'lere izin verir. */
    fun isAllowedUrl(url: String): Boolean {
        val trimmed = url.trim()
        val afterScheme = when {
            trimmed.startsWith("http://", ignoreCase = true) -> trimmed.substring(7)
            trimmed.startsWith("https://", ignoreCase = true) -> trimmed.substring(8)
            else -> return false
        }
        val authority = afterScheme.substringBefore('/').substringBefore('?').substringBefore('#')
        return authority.isNotBlank() && !authority.contains(' ')
    }

    /**
     * Native video kartları, yalnızca canlı/doğrulanmış `dynamicHomelabApps`
     * ve varsa kullanıcı özel kısayollarını üretir. Statik Homelab kartı YOKTUR.
     */
    fun buildShortcuts(
        lowLevelHost: String = DEFAULT_LOW_LEVEL_HOST,
        customShortcutsJson: String = "[]",
        dynamicHomelabApps: List<AppShortcut> = emptyList()
    ): List<AppShortcut> {
        val host = normalizeHost(lowLevelHost)
        val builtInVideo = listOf(
            // Video & Medya (native paket öncelikli)
            AppShortcut(
                id = "jellyfin",
                title = "Jellyfin",
                subtitle = "Film & Dizi · Direct Play",
                url = "http://$host:8096",
                category = CATEGORY_VIDEO,
                nativePackages = JELLYFIN_PACKAGES,
                iconKey = "jellyfin"
            ),
            AppShortcut(
                id = "youtube",
                title = "YouTube",
                subtitle = "Video Akışı · Düşük Güç",
                url = "https://m.youtube.com",
                category = CATEGORY_VIDEO,
                nativePackages = YOUTUBE_PACKAGES,
                iconKey = "youtube"
            )
        )
        val usedIds = builtInVideo.map { it.id }.toHashSet()
        val usedUrls = builtInVideo.map { normalizeUrlKey(it.url) }.toHashSet()

        val validDynamic = ArrayList<AppShortcut>(dynamicHomelabApps.size)
        for (item in dynamicHomelabApps) {
            val url = item.url.trim()
            val title = item.title.trim()
            if (title.isEmpty() || !isAllowedUrl(url)) continue
            val urlKey = normalizeUrlKey(url)
            if (item.id in usedIds || urlKey in usedUrls) continue
            usedIds.add(item.id)
            usedUrls.add(urlKey)
            validDynamic.add(
                item.copy(
                    title = title,
                    url = url,
                    category = CATEGORY_HOMELAB
                )
            )
        }

        val custom = parseCustomShortcuts(customShortcutsJson)
        if (custom.isEmpty()) return builtInVideo + validDynamic
        val uniqueCustom = custom.filter { usedIds.add(it.id) }
        return builtInVideo + validDynamic + uniqueCustom
    }

    /**
     * TCP port taraması için bilinen `low-level-homelab` aday listesi.
     * Doğrudan UI'da gösterilmez; yalnızca canlı yanıt verenler ekrana eklenir.
     */
    fun lowLevelProbeCandidates(lowLevelHost: String): List<AppShortcut> {
        val raw = lowLevelHost.trim()
        if (raw.isEmpty()) return emptyList()
        var cleaned = raw
        if (cleaned.startsWith("http://", ignoreCase = true)) {
            cleaned = cleaned.substring(7)
        } else if (cleaned.startsWith("https://", ignoreCase = true)) {
            cleaned = cleaned.substring(8)
        }
        cleaned = cleaned.substringBefore('/').trim()
        if (cleaned.isEmpty()) return emptyList()
        val host = cleaned.substringBefore(':').ifBlank { cleaned }
        return listOf(
            AppShortcut(
                id = "seerr",
                title = "Seerr",
                subtitle = "Film & Dizi İstekleri",
                url = "http://$host:5055",
                category = CATEGORY_HOMELAB,
                iconKey = "seerr"
            ),
            AppShortcut(
                id = "onyx",
                title = "Onyx Panel",
                subtitle = "Sistem & Servis Paneli",
                url = "http://$host:5100",
                category = CATEGORY_HOMELAB,
                iconKey = "onyx"
            ),
            AppShortcut(
                id = "casaos",
                title = "CasaOS",
                subtitle = "Uygulama & Depolama",
                url = "http://$host/",
                category = CATEGORY_HOMELAB,
                iconKey = "casaos"
            ),
            AppShortcut(
                id = "transmission",
                title = "Transmission",
                subtitle = "İndirme Yöneticisi",
                url = "http://$host:9091",
                category = CATEGORY_HOMELAB,
                iconKey = "transmission"
            ),
            AppShortcut(
                id = "radarr",
                title = "Radarr",
                subtitle = "Film Otomasyonu",
                url = "http://$host:7878",
                category = CATEGORY_HOMELAB,
                iconKey = "radarr"
            ),
            AppShortcut(
                id = "sonarr",
                title = "Sonarr",
                subtitle = "Dizi Otomasyonu",
                url = "http://$host:8989",
                category = CATEGORY_HOMELAB,
                iconKey = "sonarr"
            ),
            AppShortcut(
                id = "bazarr",
                title = "Bazarr",
                subtitle = "Altyazı Yönetimi",
                url = "http://$host:6767",
                category = CATEGORY_HOMELAB,
                iconKey = "bazarr"
            ),
            AppShortcut(
                id = "prowlarr",
                title = "Prowlarr",
                subtitle = "İndeksleyici Yönetimi",
                url = "http://$host:9696",
                category = CATEGORY_HOMELAB,
                iconKey = "prowlarr"
            )
        )
    }

    /**
     * Bağlı `HomelabState` içindeki `apps` ve `url` tanımlı `services` öğelerini
     * URL bazlı tekilleştirerek `CATEGORY_HOMELAB` kısayol listesine çevirir.
     */
    fun fromHomelabState(state: HomelabState?): List<AppShortcut> {
        if (state == null) return emptyList()
        val out = ArrayList<AppShortcut>()
        val seenUrls = HashSet<String>()
        val seenIds = HashSet<String>()

        for (app in state.apps) {
            val url = app.url.trim()
            val title = app.title.trim()
            if (title.isEmpty() || !isAllowedUrl(url)) continue
            val key = normalizeUrlKey(url)
            if (!seenUrls.add(key)) continue
            val id = app.id.trim().ifEmpty { "homelab_app_${out.size}" }
            if (!seenIds.add(id)) continue
            out.add(
                app.copy(
                    id = id,
                    title = title,
                    subtitle = app.subtitle.trim().ifEmpty { url },
                    url = url,
                    category = CATEGORY_HOMELAB,
                    iconKey = app.iconKey.trim().ifEmpty { "web" }
                )
            )
        }

        for (svc in state.services) {
            val url = svc.url?.trim().orEmpty()
            val name = svc.name.trim()
            if (name.isEmpty() || !isAllowedUrl(url)) continue
            val key = normalizeUrlKey(url)
            if (!seenUrls.add(key)) continue
            val id = "svc_${name.lowercase().replace(Regex("[^a-z0-9_]+"), "_")}"
            if (!seenIds.add(id)) continue
            out.add(
                AppShortcut(
                    id = id,
                    title = name,
                    subtitle = svc.subtitle?.trim().takeIf { !it.isNullOrEmpty() } ?: svc.status.ifBlank { url },
                    url = url,
                    category = CATEGORY_HOMELAB,
                    iconKey = svc.iconKey.trim().ifEmpty { name.lowercase() }
                )
            )
        }

        return out
    }

    /**
     * API'den gelen dinamik uygulamalar öncelikli olacak şekilde
     * API + canlı TCP keşfi sonuçlarını URL bazlı birleştirir.
     */
    fun mergeDynamicHomelabApps(
        apiApps: List<AppShortcut>,
        probedApps: List<AppShortcut>
    ): List<AppShortcut> {
        val out = ArrayList<AppShortcut>(apiApps.size + probedApps.size)
        val seenUrls = HashSet<String>()
        val seenIds = HashSet<String>()
        for (item in apiApps + probedApps) {
            val url = item.url.trim()
            val title = item.title.trim()
            if (title.isEmpty() || !isAllowedUrl(url)) continue
            val key = normalizeUrlKey(url)
            if (!seenUrls.add(key)) continue
            if (!seenIds.add(item.id)) continue
            out.add(item.copy(title = title, url = url, category = CATEGORY_HOMELAB))
        }
        return out
    }

    private fun normalizeUrlKey(url: String): String =
        url.trim().trimEnd('/').lowercase()

    /**
     * Tercihlerde saklanan özel kısayol JSON dizisini güvenli şekilde ayrıştırır.
     * Geçersiz JSON veya `http://`/`https://` dışı URL'ler sessizce atlanır.
     */
    fun parseCustomShortcuts(json: String): List<AppShortcut> {
        if (json.isBlank()) return emptyList()
        val array = try {
            JSONArray(json)
        } catch (_: JSONException) {
            return emptyList()
        }
        val result = ArrayList<AppShortcut>(array.length())
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val title = obj.optString("title", "").trim()
            val url = obj.optString("url", "").trim()
            if (title.isEmpty() || !isAllowedUrl(url)) continue
            val id = obj.optString("id", "").trim().ifEmpty { "custom_$i" }
            val subtitle = obj.optString("subtitle", "").trim().ifEmpty { url }
            val category = obj.optString("category", CATEGORY_CUSTOM).trim().ifEmpty { CATEGORY_CUSTOM }
            val iconKey = obj.optString("iconKey", "").trim().ifEmpty {
                obj.optString("icon_key", "web").trim().ifEmpty { "web" }
            }
            val nativePackages = parseStringArray(obj, "nativePackages", "native_packages")
            result.add(
                AppShortcut(
                    id = id,
                    title = title,
                    subtitle = subtitle,
                    url = url,
                    category = category,
                    nativePackages = nativePackages,
                    iconKey = iconKey
                )
            )
        }
        return result
    }

    private fun parseStringArray(obj: JSONObject, primaryKey: String, fallbackKey: String): List<String> {
        val arr = obj.optJSONArray(primaryKey) ?: obj.optJSONArray(fallbackKey) ?: return emptyList()
        val out = ArrayList<String>(arr.length())
        for (i in 0 until arr.length()) {
            val item = (arr.opt(i) as? String)?.trim().orEmpty()
            if (item.isNotEmpty()) out.add(item)
        }
        return out
    }

    /**
     * Kısayolun öncelik listesindeki kurulu ilk native Android paketini döner;
     * hiçbiri kurulu değilse `null` döner (WebView yedeği için).
     */
    fun resolveNativePackage(
        shortcut: AppShortcut,
        installedChecker: (String) -> Boolean
    ): String? = shortcut.nativePackages.firstOrNull { pkg ->
        pkg.isNotBlank() && installedChecker(pkg)
    }
}
