package com.vision.kiosk.ui

import com.vision.kiosk.model.MediaKind
import com.vision.kiosk.model.MediaState

/**
 * Medya sekmesi görünüm ve bellek karar yardımcıları.
 * Saf Kotlin sınıfıdır (`android.*` bağımlılığı yoktur; JVM'de test edilebilir).
 */
object MediaDisplayHelper {

    /** Tab A9 (v2) iki aşamalı kapak görseli decode tavanı (piksel). */
    const val MAX_ARTWORK_PX = 1280

    enum class ArtworkAction {
        SHOW_CACHED,
        DECODE,
        CLEAR_FALLBACK,
        HIDE_NIGHT
    }

    /** Video (`16:9`) için `true`, müzik (`1:1`) için `false` döner. */
    fun isWideAspect(state: MediaState): Boolean = when (state.aspect.trim()) {
        "16:9" -> true
        "1:1" -> false
        else -> state.mediaKind == MediaKind.VIDEO
    }

    /** `<Cihaz Adı> · <Uygulama>` rozeti metnini biçimler. */
    fun formatSourceLabel(deviceName: String, app: String): String {
        val cleanDevice = deviceName.trim()
        val cleanApp = app.trim()
        return when {
            cleanDevice.isNotEmpty() && cleanApp.isNotEmpty() -> "$cleanDevice · $cleanApp"
            cleanDevice.isNotEmpty() -> cleanDevice
            cleanApp.isNotEmpty() -> cleanApp
            else -> "PC"
        }
    }

    /** Yerel LAN IPv4 ve portu `IP:Port` olarak biçimler; IP yoksa `null` döner. */
    fun formatEndpoint(ipv4: String?, port: Int): String? {
        val cleanIp = ipv4?.trim().orEmpty()
        return if (cleanIp.isNotEmpty()) "$cleanIp:$port" else null
    }

    /**
     * Gece modu, mevcut `artHash` ve `artBase64` varlığına göre kapak görseli
     * aksiyonunu belirler (aynı hash için gereksiz decode'u önler).
     */
    fun decideArtworkAction(
        state: MediaState?,
        nightActive: Boolean,
        renderedArtHash: String,
        hasValidBitmap: Boolean
    ): ArtworkAction {
        if (nightActive) return ArtworkAction.HIDE_NIGHT
        if (state == null) return ArtworkAction.CLEAR_FALLBACK
        val hash = state.artHash.trim()
        if (hash.isEmpty()) return ArtworkAction.CLEAR_FALLBACK
        if (hash == renderedArtHash && hasValidBitmap) return ArtworkAction.SHOW_CACHED
        if (!state.artBase64.isNullOrBlank()) return ArtworkAction.DECODE
        return ArtworkAction.CLEAR_FALLBACK
    }

    /**
     * İki aşamalı `BitmapFactory` decode sırasında piksel boyutlarını
     * `[maxWidth] × [maxHeight]` içinde tutacak 2'nin katı `inSampleSize` değerini hesaplar.
     */
    fun calculateInSampleSize(
        rawWidth: Int,
        rawHeight: Int,
        maxWidth: Int,
        maxHeight: Int
    ): Int {
        if (rawWidth <= 0 || rawHeight <= 0 || maxWidth <= 0 || maxHeight <= 0) return 1
        var inSampleSize = 1
        while ((rawWidth / inSampleSize) > maxWidth || (rawHeight / inSampleSize) > maxHeight) {
            inSampleSize *= 2
        }
        return inSampleSize
    }

    /** Kapak kenarındaki en yaygın rengi verir (yarı saydam pikseller sayılmaz). */
    fun edgeColor(pixels: IntArray): Int? {
        val solid = pixels.filter { (it ushr 24) >= 128 }
        val group = solid.groupBy { it and 0xF0F0F0 }.values.maxByOrNull { it.size } ?: return null
        fun average(shift: Int) = group.sumOf { (it ushr shift) and 0xFF } / group.size
        return (0xFF shl 24) or (average(16) shl 16) or (average(8) shl 8) or average(0)
    }

    /** Verilen zeminde daha okunaklı olan yazı rengi: siyah ya da beyaz. */
    fun inkFor(background: Int): Int {
        fun linear(shift: Int): Double {
            val v = ((background ushr shift) and 0xFF) / 255.0
            return if (v <= 0.04045) v / 12.92 else Math.pow((v + 0.055) / 1.055, 2.4)
        }
        val luminance = 0.2126 * linear(16) + 0.7152 * linear(8) + 0.0722 * linear(0)
        // Siyah ve beyazın kontrastı yaklaşık 0.179 parlaklıkta eşitlenir.
        return if (luminance > 0.179) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
    }
}
