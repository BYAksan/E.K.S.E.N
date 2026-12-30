package com.vision.kiosk.data

import com.vision.kiosk.BuildConfig
import com.vision.kiosk.ui.WeatherGroup
import android.content.Context
import android.content.SharedPreferences
import com.vision.kiosk.model.ScreenMode
import com.vision.kiosk.model.VisionTheme
import com.vision.kiosk.model.VisualProfile

/**
 * SharedPreferences sarmalayıcısı. Kiosk ayarları burada tutulur;
 * önbellekli hava durumu ve yerel to-do JSON'u da bu dosyada saklanır.
 */
class VisionPrefs private constructor(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var homelabBaseUrl: String
        get() = prefs.getString(KEY_HOMELAB_BASE_URL, "") ?: ""
        set(value) = prefs.edit().putString(KEY_HOMELAB_BASE_URL, value).apply()

    var homelabApiKey: String
        get() = prefs.getString(KEY_HOMELAB_API_KEY, "") ?: ""
        set(value) = prefs.edit().putString(KEY_HOMELAB_API_KEY, value).apply()

    var pollIntervalSec: Int
        get() = prefs.getInt(KEY_POLL_INTERVAL_SEC, DEFAULT_POLL_INTERVAL_SEC).coerceIn(1, 60)
        set(value) = prefs.edit().putInt(KEY_POLL_INTERVAL_SEC, value.coerceIn(1, 60)).apply()

    var cityName: String
        get() = prefs.getString(KEY_CITY_NAME, DEFAULT_CITY_NAME) ?: DEFAULT_CITY_NAME
        set(value) = prefs.edit().putString(KEY_CITY_NAME, value).apply()

    /** Seçilen ilin adı; koordinat elle girildiyse ya da eski kurulumda boş. */
    var provinceName: String
        get() = prefs.getString("province_name", "") ?: ""
        set(value) = prefs.edit().putString("province_name", value).apply()

    fun setPlace(place: Place) {
        provinceName = place.province.name
        cityName = place.label
        latitude = place.district.latitude
        longitude = place.district.longitude
    }

    /**
     * İlk kurulum ekranı gösterilsin mi. İlk çağrıda karar verilip saklanır: kayıtlı ayarı olan
     * (güncellenen) kurulumda gösterilmez. Başka bir ayar yazılmadan önce çağrılmalı.
     */
    fun needsSetup(): Boolean {
        if (!prefs.contains(KEY_SETUP_DONE)) {
            prefs.edit().putBoolean(KEY_SETUP_DONE, prefs.all.isNotEmpty()).apply()
        }
        return !prefs.getBoolean(KEY_SETUP_DONE, true)
    }

    fun finishSetup() {
        prefs.edit().putBoolean(KEY_SETUP_DONE, true).apply()
    }

    var latitude: Double
        get() = readDouble(KEY_LATITUDE, DEFAULT_LATITUDE)
        set(value) = writeDouble(KEY_LATITUDE, value)

    var longitude: Double
        get() = readDouble(KEY_LONGITUDE, DEFAULT_LONGITUDE)
        set(value) = writeDouble(KEY_LONGITUDE, value)

    var theme: VisionTheme
        get() = VisionTheme.fromKey(prefs.getString(KEY_THEME, null))
        set(value) = prefs.edit().putString(KEY_THEME, value.key).apply()

    /** Elle seçilen stilin durumu ([com.vision.kiosk.ui.ThemeHold]). */
    var themeHold: String?
        get() = prefs.getString("theme_hold", null)
        set(value) = prefs.edit().putString("theme_hold", value).apply()

    var autoThemeDayNight: Boolean
        get() = prefs.getBoolean("theme_auto_day_night", false)
        set(value) = prefs.edit().putBoolean("theme_auto_day_night", value).apply()

    var dayTheme: VisionTheme
        get() = VisionTheme.fromKey(prefs.getString("theme_day", VisionTheme.PAPER.key))
        set(value) = prefs.edit().putString("theme_day", value.key).apply()

    var eveningTheme: VisionTheme
        get() = VisionTheme.fromKey(prefs.getString("theme_evening", VisionTheme.IVORY.key))
        set(value) = prefs.edit().putString("theme_evening", value.key).apply()

    var autoThemeWeather: Boolean
        get() = prefs.getBoolean("theme_auto_weather", false)
        set(value) = prefs.edit().putBoolean("theme_auto_weather", value).apply()

    /** Havaya atanmış stil; null ise o havada stil değişmez. Yağmur ve kar hazır gelir. */
    fun weatherTheme(group: WeatherGroup): VisionTheme? {
        val fallback = when (group) {
            WeatherGroup.RAIN -> VisionTheme.RAIN.key
            WeatherGroup.SNOW -> VisionTheme.SNOW.key
            else -> ""
        }
        val key = prefs.getString("theme_weather_${group.key}", fallback).orEmpty()
        return if (key.isEmpty()) null else VisionTheme.fromKey(key)
    }

    fun setWeatherTheme(group: WeatherGroup, theme: VisionTheme?) {
        prefs.edit().putString("theme_weather_${group.key}", theme?.key.orEmpty()).apply()
    }

    /** Teams ve Outlook bildirimleri yalnız hafta içi bu saatlerde gösterilir. */
    var workHoursEnabled: Boolean
        get() = prefs.getBoolean("work_hours_enabled", true)
        set(value) = prefs.edit().putBoolean("work_hours_enabled", value).apply()

    var workStartMinutes: Int
        get() = prefs.getInt("work_start_minutes", 9 * 60)
        set(value) = prefs.edit().putInt("work_start_minutes", value).apply()

    var workEndMinutes: Int
        get() = prefs.getInt("work_end_minutes", 18 * 60)
        set(value) = prefs.edit().putInt("work_end_minutes", value).apply()

    /** Teams/Outlook satırlarında metni gösterme. */
    var hideWorkNotificationText: Boolean
        get() = prefs.getBoolean("hide_work_notification_text", false)
        set(value) = prefs.edit().putBoolean("hide_work_notification_text", value).apply()

    var nightModeScheduleEnabled: Boolean
        get() = prefs.getBoolean(KEY_NIGHT_MODE_SCHEDULE_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_NIGHT_MODE_SCHEDULE_ENABLED, value).apply()

    /** Gece karartma başlangıcı, günün dakikası olarak (varsayılan 02:00 = 120). */
    var nightStartMinutes: Int
        get() = prefs.getInt(KEY_NIGHT_START_MINUTES, DEFAULT_NIGHT_START_MINUTES)
        set(value) = prefs.edit().putInt(KEY_NIGHT_START_MINUTES, value.coerceIn(0, 1439)).apply()

    /** Gece karartma bitişi, günün dakikası olarak (varsayılan 08:00 = 480). */
    var nightEndMinutes: Int
        get() = prefs.getInt(KEY_NIGHT_END_MINUTES, DEFAULT_NIGHT_END_MINUTES)
        set(value) = prefs.edit().putInt(KEY_NIGHT_END_MINUTES, value.coerceIn(0, 1439)).apply()

    var lastScreenMode: ScreenMode
        get() = ScreenMode.fromKey(prefs.getString(KEY_LAST_SCREEN_MODE, null))
        set(value) = prefs.edit().putString(KEY_LAST_SCREEN_MODE, value.key).apply()

    /** 180° ters ekran (reverseLandscape) tercihi; varsayılan false. */
    var isFlipped180: Boolean
        get() = prefs.getBoolean(KEY_FLIPPED_180, false)
        set(value) = prefs.edit().putBoolean(KEY_FLIPPED_180, value).apply()

    var cachedWeatherJson: String?
        get() = prefs.getString(KEY_CACHED_WEATHER_JSON, null)
        set(value) = prefs.edit().putString(KEY_CACHED_WEATHER_JSON, value).apply()

    var cachedWeatherTimestamp: Long
        get() = prefs.getLong(KEY_CACHED_WEATHER_TIMESTAMP, 0L)
        set(value) = prefs.edit().putLong(KEY_CACHED_WEATHER_TIMESTAMP, value).apply()

    var pairedMediaDevicesJson: String
        get() = prefs.getString(KEY_PAIRED_MEDIA_DEVICES_JSON, "[]") ?: "[]"
        set(value) = prefs.edit().putString(KEY_PAIRED_MEDIA_DEVICES_JSON, value).apply()

    var mediaPort: Int
        get() = validateMediaPort(prefs.getInt(KEY_MEDIA_PORT, DEFAULT_MEDIA_PORT))
        set(value) = prefs.edit().putInt(KEY_MEDIA_PORT, validateMediaPort(value)).apply()

    var visualProfile: VisualProfile
        // Ayar kaldırıldı (Sade ile Zengin ayırt edilmiyordu); herkes az güç harcayan yolu kullanır.
        get() = VisualProfile.BALANCED
        set(value) = prefs.edit().putString(KEY_VISUAL_PROFILE, value.key).apply()

    var aiProfilesJson: String
        get() = prefs.getString(KEY_AI_PROFILES_JSON, "[]") ?: "[]"
        set(value) = prefs.edit().putString(KEY_AI_PROFILES_JSON, value).apply()

    var activeAiProfileId: String
        get() = prefs.getString(KEY_ACTIVE_AI_PROFILE_ID, "") ?: ""
        set(value) = prefs.edit().putString(KEY_ACTIVE_AI_PROFILE_ID, value).apply()

    var aiChatHistoryJson: String
        get() = prefs.getString(KEY_AI_CHAT_HISTORY_JSON, "[]") ?: "[]"
        set(value) = prefs.edit().putString(KEY_AI_CHAT_HISTORY_JSON, value).apply()

    var aiTtsEnabled: Boolean
        get() = prefs.getBoolean(KEY_AI_TTS_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_AI_TTS_ENABLED, value).apply()

    var aiSubMode: String
        get() = prefs.getString(KEY_AI_SUB_MODE, DEFAULT_AI_SUB_MODE) ?: DEFAULT_AI_SUB_MODE
        set(value) = prefs.edit().putString(KEY_AI_SUB_MODE, value).apply()

    var hermesWebUrl: String
        get() = prefs.getString(KEY_HERMES_WEB_URL, DEFAULT_HERMES_WEB_URL) ?: DEFAULT_HERMES_WEB_URL
        set(value) = prefs.edit().putString(KEY_HERMES_WEB_URL, value).apply()

    var marketWatchlistJson: String
        get() = prefs.getString(KEY_MARKET_WATCHLIST_JSON, "[]") ?: "[]"
        set(value) = prefs.edit().putString(KEY_MARKET_WATCHLIST_JSON, value).apply()

    /** Aramayla eklenen sembollerin görünen adları: {"THYAO.IS": "Turk Hava Yollari"}. */
    var marketNamesJson: String
        get() = prefs.getString("market_names_json", "{}") ?: "{}"
        set(value) = prefs.edit().putString("market_names_json", value).apply()

    var cachedMarketJson: String?
        get() = prefs.getString(KEY_CACHED_MARKET_JSON, null)
        set(value) = prefs.edit().putString(KEY_CACHED_MARKET_JSON, value).apply()

    var cachedMarketTimestamp: Long
        get() = prefs.getLong(KEY_CACHED_MARKET_TIMESTAMP, 0L)
        set(value) = prefs.edit().putLong(KEY_CACHED_MARKET_TIMESTAMP, value).apply()

    var lowLevelHost: String
        get() = prefs.getString(KEY_LOW_LEVEL_HOST, DEFAULT_LOW_LEVEL_HOST) ?: DEFAULT_LOW_LEVEL_HOST
        set(value) = prefs.edit().putString(KEY_LOW_LEVEL_HOST, value).apply()

    var customAppShortcutsJson: String
        get() = prefs.getString(KEY_CUSTOM_APP_SHORTCUTS_JSON, "[]") ?: "[]"
        set(value) = prefs.edit().putString(KEY_CUSTOM_APP_SHORTCUTS_JSON, value).apply()

    /** Medyası gösterilen ve yönetilen PC. */
    var selectedPcDeviceId: String
        get() = prefs.getString(KEY_SELECTED_PC_DEVICE_ID, "") ?: ""
        set(value) = prefs.edit().putString(KEY_SELECTED_PC_DEVICE_ID, value).apply()

    /** Boşta Eko Kehribar zaman aşımı (dakika): 0 (kapalı), 5, 10 (varsayılan), 15. */
    var idleEcoTimeoutMin: Int
        get() = validateIdleEcoTimeout(prefs.getInt(KEY_IDLE_ECO_TIMEOUT_MIN, DEFAULT_IDLE_ECO_TIMEOUT_MIN))
        set(value) = prefs.edit().putInt(KEY_IDLE_ECO_TIMEOUT_MIN, validateIdleEcoTimeout(value)).apply()

    private fun readDouble(key: String, default: Double): Double {
        val bits = prefs.getLong(key, java.lang.Double.doubleToRawLongBits(default))
        return java.lang.Double.longBitsToDouble(bits)
    }

    private fun writeDouble(key: String, value: Double) {
        prefs.edit().putLong(key, java.lang.Double.doubleToRawLongBits(value)).apply()
    }

    companion object {
        private const val PREFS_NAME = "vision_kiosk_prefs"

        private const val KEY_HOMELAB_BASE_URL = "homelab_base_url"
        private const val KEY_HOMELAB_API_KEY = "homelab_api_key"
        private const val KEY_POLL_INTERVAL_SEC = "poll_interval_sec"
        private const val KEY_CITY_NAME = "city_name"
        private const val KEY_SETUP_DONE = "setup_done"
        private const val KEY_LATITUDE = "latitude"
        private const val KEY_LONGITUDE = "longitude"
        private const val KEY_THEME = "theme"
        private const val KEY_NIGHT_MODE_SCHEDULE_ENABLED = "night_mode_schedule_enabled"
        private const val KEY_NIGHT_START_MINUTES = "night_start_minutes"
        private const val KEY_NIGHT_END_MINUTES = "night_end_minutes"
        private const val KEY_LAST_SCREEN_MODE = "last_screen_mode"
        private const val KEY_FLIPPED_180 = "flipped_180"
        private const val KEY_CACHED_WEATHER_JSON = "cached_weather_json"
        private const val KEY_CACHED_WEATHER_TIMESTAMP = "cached_weather_timestamp"
        private const val KEY_PAIRED_MEDIA_DEVICES_JSON = "paired_media_devices_json"
        private const val KEY_MEDIA_PORT = "media_port"
        private const val KEY_VISUAL_PROFILE = "visual_profile"
        private const val KEY_AI_PROFILES_JSON = "ai_profiles_json"
        private const val KEY_ACTIVE_AI_PROFILE_ID = "active_ai_profile_id"
        private const val KEY_AI_CHAT_HISTORY_JSON = "ai_chat_history_json"
        private const val KEY_AI_TTS_ENABLED = "ai_tts_enabled"
        private const val KEY_AI_SUB_MODE = "ai_sub_mode"
        private const val KEY_HERMES_WEB_URL = "hermes_web_url"
        private const val KEY_MARKET_WATCHLIST_JSON = "market_watchlist_json"
        private const val KEY_CACHED_MARKET_JSON = "cached_market_json"
        private const val KEY_CACHED_MARKET_TIMESTAMP = "cached_market_timestamp"
        private const val KEY_LOW_LEVEL_HOST = "low_level_host"
        private const val KEY_CUSTOM_APP_SHORTCUTS_JSON = "custom_app_shortcuts_json"
        private const val KEY_SELECTED_PC_DEVICE_ID = "selected_pc_device_id"
        private const val KEY_IDLE_ECO_TIMEOUT_MIN = "idle_eco_timeout_min"

        private const val DEFAULT_POLL_INTERVAL_SEC = 3
        private const val DEFAULT_CITY_NAME = BuildConfig.DEFAULT_CITY
        private const val DEFAULT_LATITUDE = BuildConfig.DEFAULT_LATITUDE
        private const val DEFAULT_LONGITUDE = BuildConfig.DEFAULT_LONGITUDE
        private const val DEFAULT_NIGHT_START_MINUTES = 120 // 02:00
        private const val DEFAULT_NIGHT_END_MINUTES = 480   // 08:00
        const val DEFAULT_LOW_LEVEL_HOST = BuildConfig.DEFAULT_APP_HOST
        const val DEFAULT_AI_SUB_MODE = "hermes"
        const val DEFAULT_HERMES_WEB_URL = BuildConfig.DEFAULT_HERMES_WEB_URL
        const val DEFAULT_IDLE_ECO_TIMEOUT_MIN = 90
        val VALID_IDLE_ECO_TIMEOUTS: Set<Int> = setOf(0, 5, 15, 30, 60, 90, 120)
        const val DEFAULT_MEDIA_PORT = 8765
        const val MIN_MEDIA_PORT = 1024
        const val MAX_MEDIA_PORT = 65535

        fun validateIdleEcoTimeout(minutes: Int): Int =
            if (minutes in VALID_IDLE_ECO_TIMEOUTS) minutes else DEFAULT_IDLE_ECO_TIMEOUT_MIN

        fun validateMediaPort(port: Int): Int =
            if (port in MIN_MEDIA_PORT..MAX_MEDIA_PORT) port else DEFAULT_MEDIA_PORT

        @Volatile
        private var instance: VisionPrefs? = null

        fun get(context: Context): VisionPrefs =
            instance ?: synchronized(this) {
                instance ?: VisionPrefs(context.applicationContext).also { instance = it }
            }
    }
}
