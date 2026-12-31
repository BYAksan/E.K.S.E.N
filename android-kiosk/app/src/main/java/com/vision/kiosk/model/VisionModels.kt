package com.vision.kiosk.model

import com.vision.kiosk.R

/**
 * Seçilebilir görsel temalar. Çalışma zamanında yalnızca seçili tema
 * bellekte tutulur; diğer temalar ek RAM harcamaz.
 */
enum class VisionTheme(val key: String, val displayName: String, val styleRes: Int) {
    OBSIDIAN("obsidian", "Obsidyen Enstrüman", R.style.Theme_Vision_Obsidian),
    WARM_STUDIO("warm_studio", "Sıcak Atölye", R.style.Theme_Vision_WarmStudio),
    CLASSIC_MIRROR("classic_mirror", "Klasik MagicMirror", R.style.Theme_Vision_ClassicMirror),
    CYBER_TERMINAL("cyber_terminal", "Siber Terminal", R.style.Theme_Vision_CyberTerminal),
    PAPER("paper", "Açık Kâğıt", R.style.Theme_Vision_Paper),
    IVORY("ivory", "Siyah ve Fildişi", R.style.Theme_Vision_Ivory),
    MOON("moon", "Ay Işığı", R.style.Theme_Vision_Moon),
    EMBER("ember", "Kor", R.style.Theme_Vision_Ember),
    DUNE("dune", "Kumul", R.style.Theme_Vision_Dune),
    POSTER("poster", "Afiş", R.style.Theme_Vision_Poster),
    ORBIT("orbit", "Yörünge", R.style.Theme_Vision_Orbit),
    AURORA("aurora", "Kuzey Işıkları", R.style.Theme_Vision_Aurora),
    RAIN("rain", "Yağmurlu Cam", R.style.Theme_Vision_Rain),
    SNOW("snow", "Kar Yağışı", R.style.Theme_Vision_Snow),
    DIAL("dial", "Kadran", R.style.Theme_Vision_Dial),
    BOARD("board", "Pano", R.style.Theme_Vision_Board),
    WORDS("words", "Kelime Saati", R.style.Theme_Vision_Words);

    companion object {
        fun fromKey(key: String?): VisionTheme =
            entries.firstOrNull { it.key == key } ?: IVORY
    }
}

/** Altı ana ekran sekmesi; yalnızca manuel geçiş vardır. */
enum class ScreenMode(val key: String) {
    MAGIC_MIRROR("magic_mirror"),
    INFO_PANEL("info_panel"),
    DASHBOARD("dashboard"),
    AI("ai"),
    PC_MEDIA("pc_media"),
    APPS("apps");

    companion object {
        fun fromKey(key: String?): ScreenMode =
            when (key) {
                "media" -> PC_MEDIA
                else -> entries.firstOrNull { it.key == key } ?: MAGIC_MIRROR
            }
    }
}

/** Güç/görsel efekt profili; varsayılan Dengeli (düşük güç). */
enum class VisualProfile(val key: String) {
    BALANCED("balanced"),
    RICH("rich");

    companion object {
        fun fromKey(key: String?): VisualProfile =
            entries.firstOrNull { it.key == key } ?: BALANCED
    }
}

/** OpenAI-uyumlu AI asistan bağlantı profili. */
data class AiProfile(
    val id: String,
    val name: String,
    val baseUrl: String,
    val apiKey: String = "",
    val defaultModel: String = "",
    val systemPrompt: String = ""
)

/** AI sohbet mesajı. */
data class ChatMessage(
    val id: String,
    val role: String,
    val content: String,
    val timestampMs: Long = 0L,
    val model: String = ""
)

/** Canlı piyasa/borsa kotasyonu. */
data class MarketQuote(
    val symbol: String,
    val displayName: String,
    val price: Double,
    val changePercent: Double,
    val currency: String = "",
    val updatedAtMs: Long = 0L,
    val isMarketClosed: Boolean = false,
    val dayLow: Double? = null,
    val dayHigh: Double? = null
)

/** Uygulamalar sekmesi kısayol kartı (native paket öncelikli veya WebView). */
data class AppShortcut(
    val id: String,
    val title: String,
    val subtitle: String,
    val url: String,
    val category: String,
    val nativePackages: List<String> = emptyList(),
    val iconKey: String = ""
)

/** PC canlı toplantı / mikrofon varlık durumu. */
data class PcPresence(
    val inMeeting: Boolean = false,
    val micActive: Boolean = false,
    val app: String = ""
)

/** Windows PC'den gelen sessiz iş bildirimi özeti (Teams/Mail). */
data class WorkNotificationItem(
    val id: String,
    val deviceId: String,
    val deviceName: String,
    val app: String,
    val title: String,
    val body: String,
    val timestamp: String,
    val focusButtonId: String? = null
)

/** Bağlı bir PC ajanının özet durumu ve yetenekleri. */
data class ConnectedPcInfo(
    val deviceId: String,
    val deviceName: String,
    val osName: String = "",
    val capabilities: List<String> = emptyList(),
    val workNotifications: List<WorkNotificationItem> = emptyList(),
    val mediaState: MediaState? = null,
    val presence: PcPresence? = null
)

/** Canlı USB/pil güç durumu sınıfı. */
enum class BatteryPowerState {
    CHARGING,
    CAP_STABLE,
    DRAINING,
    WARM,
    ON_BATTERY
}

/** Anlık pil ve net watt ölçüm özeti. */
data class BatteryPowerSnapshot(
    val percent: Int,
    val voltageMv: Int,
    val currentNowMa: Double,
    val currentAvgMa: Double,
    val netWatts: Double,
    val tempC: Double,
    val pluggedSource: String,
    val statusLabel: String,
    val state: BatteryPowerState,
    val isAtProtectionCap: Boolean
)

/** GET /api/state -> host nesnesi. */
data class HostMetrics(
    val cpuPercent: Double,
    val ramUsedMb: Int,
    val ramTotalMb: Int,
    val tempC: Double,
    val diskUsedPercent: Double,
    val uptimeHours: Int
)

data class ServiceItem(
    val name: String,
    val status: String,
    val url: String? = null,
    val subtitle: String? = null,
    val iconKey: String = ""
)

data class ActionItem(
    val id: String,
    val label: String,
    val category: String,
    val confirmRequired: Boolean
)

data class TodoItem(
    val id: String,
    val title: String,
    val done: Boolean,
    val isLocal: Boolean = false,
    val dueTime: String? = null,
    val category: String? = null
)

enum class AgentState { WAITING, MAYBE_WAITING, ERROR, WORKING, DONE }

/** Bilgisayardaki bir yapay zekâ ajanı: yalnız uygulama, konu başlığı ve durum. */
data class PcAgent(
    val app: String,
    val title: String,
    val state: AgentState,
    val pcName: String = "",
    /** Tamamlanan karenin ekrandan kalkacağı an (tablet saati); diğer durumlarda null. */
    val removeAtMs: Long? = null,
    /** Sohbetin claude.ai adresi; yoksa kareye dokunmak yalnız uygulamayı açar. */
    val url: String = ""
)

/** Bağlı PC'nin gönderdiği kaynak kullanımı. */
data class PcHostStats(
    val cpuPercent: Double,
    val ramUsedMb: Int,
    val ramTotalMb: Int,
    val diskUsedPercent: Double,
    val uptimeHours: Double,
    val batteryPercent: Int?,
    val charging: Boolean
)

/** v2 opsiyonel alanlar */
data class NotificationItem(
    val id: String,
    val source: String,
    val title: String,
    val body: String,
    val timestamp: String,
    val priority: String = "normal"
)

data class TickerItem(val symbol: String, val price: Double, val changePercent: Double)

data class NewsItem(val title: String, val source: String, val url: String)

/** GET /api/state kökü (v2 alanları opsiyonel). */
data class HomelabState(
    val timestamp: String,
    val host: HostMetrics?,
    val services: List<ServiceItem>,
    val actions: List<ActionItem>,
    val todos: List<TodoItem>,
    val notifications: List<NotificationItem> = emptyList(),
    val tickers: List<TickerItem> = emptyList(),
    val news: List<NewsItem> = emptyList(),
    val apps: List<AppShortcut> = emptyList()
)

/** POST /api/actions/{action_id} yanıtı. */
data class ActionResult(val ok: Boolean, val message: String)

/** Open-Meteo hava durumu (API anahtarsız, 30 dk yerel önbellek). */
data class WeatherData(
    val temperatureC: Double,
    val weatherCode: Int,
    val descriptionTr: String,
    val minTempC: Double,
    val maxTempC: Double,
    val windSpeedKmh: Double,
    val fetchedAtMillis: Long,
    val cityName: String,
    /** Günün dakikası; bilinmiyorsa -1. */
    val sunriseMinutes: Int = -1,
    val sunsetMinutes: Int = -1,
    /** Saat 00..23 için yağış olasılığı (%); bilinmiyorsa boş. */
    val rainByHour: List<Int> = emptyList()
)

/** PC medya ajanı oynatma durumu (wire: "playing" | "paused" | "stopped"). */
enum class MediaPlaybackStatus(val wire: String) {
    PLAYING("playing"),
    PAUSED("paused"),
    STOPPED("stopped");

    companion object {
        fun fromWire(value: String?): MediaPlaybackStatus? =
            entries.firstOrNull { it.wire == value }
    }
}

/** Medya türü (wire: "music" | "video"). */
enum class MediaKind(val wire: String) {
    MUSIC("music"),
    VIDEO("video");

    companion object {
        fun fromWire(value: String?): MediaKind? =
            entries.firstOrNull { it.wire == value }
    }
}

/** Tabletten PC'ye gönderilen oynatma ve ses komutları. */
enum class MediaCommand(val action: String) {
    PLAY_PAUSE("play_pause"),
    NEXT("next"),
    PREVIOUS("previous"),
    VOLUME_UP("volume_up"),
    VOLUME_DOWN("volume_down"),
    VOLUME_MUTE("volume_mute");

    companion object {
        fun fromAction(action: String?): MediaCommand? =
            entries.firstOrNull { it.action == action }
    }
}

/** Aktif medya oturumunun normalize edilmiş anlık durumu. */
data class MediaState(
    val status: MediaPlaybackStatus,
    val mediaKind: MediaKind,
    val aspect: String,
    val app: String,
    val title: String,
    val artist: String,
    val artHash: String,
    val artBase64: String? = null,
    val deviceId: String = "",
    val deviceName: String = "",
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    /** PC'de aynı anda açık medya kaynakları (yalnızca birden fazlaysa dolu). */
    val sources: List<String> = emptyList()
)

/** Eşleşmiş bir PC'nin kalıcı kimlik/hash kaydı (plaintext token asla saklanmaz). */
data class PairedMediaDevice(
    val deviceId: String,
    val deviceName: String,
    val tokenHash: String,
    val pairedAtMs: Long = 0L,
    /** İş: Teams/Outlook bildirimleri ve toplantı durumu. Aynı anda tek bilgisayarda açık. */
    val work: Boolean = false,
    /** Homelab: bilgisayar sağlığı ve ajanlar. Aynı anda tek bilgisayarda açık. */
    val homelab: Boolean = false
)

/** Yalnız bir bilgisayarda açık olabilen özellikler; medya her bilgisayardan seçilebilir. */
enum class PcFeature { WORK, HOMELAB }

/** Monitör ekranındaki bir bilgisayar; [stats] null ise şu an veri gelmiyor. */
data class MonitoredPc(
    val deviceId: String,
    val name: String,
    val stats: PcHostStats?,
    val homelab: Boolean = true
)

/** M1 -> M2 UI anlık görünüm verisi. */
data class MediaDisplaySnapshot(
    val activeState: MediaState? = null,
    val connectedCount: Int = 0
)

/** Eşleştirme tamamlama sonucu. */
sealed class PairResult {
    data class Success(val device: PairedMediaDevice, val token: String) : PairResult()
    data class Error(val reason: String) : PairResult()
}
