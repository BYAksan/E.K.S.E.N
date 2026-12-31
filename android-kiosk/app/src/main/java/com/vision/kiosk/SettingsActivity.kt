package com.vision.kiosk

import com.vision.kiosk.util.TabletWorkNotifications
import android.annotation.SuppressLint
import android.app.TimePickerDialog
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Debug
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.inputmethod.EditorInfo
import android.widget.ImageView
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.view.ViewCompat
import androidx.core.widget.doAfterTextChanged
import com.vision.kiosk.data.AiProfileStore
import com.vision.kiosk.data.ApiResult
import com.vision.kiosk.data.BistList
import com.vision.kiosk.data.HomelabApiClient
import com.vision.kiosk.data.LanKind
import com.vision.kiosk.data.LanScanner
import com.vision.kiosk.data.LanService
import com.vision.kiosk.data.MarketClient
import com.vision.kiosk.data.OpenAiChatClient
import com.vision.kiosk.data.SymbolHit
import com.vision.kiosk.data.SymbolSearch
import com.vision.kiosk.data.VisionPrefs
import com.vision.kiosk.databinding.ActivitySettingsBinding
import com.vision.kiosk.media.MediaHostRuntime
import com.vision.kiosk.model.ConnectedPcInfo
import com.vision.kiosk.model.PairedMediaDevice
import com.vision.kiosk.model.PcFeature
import com.vision.kiosk.media.MediaPairingManager
import com.vision.kiosk.model.AiProfile
import com.vision.kiosk.model.ScreenMode
import com.vision.kiosk.model.VisionTheme
import com.vision.kiosk.ui.ActiveTheme
import com.vision.kiosk.ui.AppIconRow
import com.vision.kiosk.ui.WeatherGroup
import com.vision.kiosk.ui.ThemeSchedule
import com.vision.kiosk.data.PrefsWeatherCache
import com.vision.kiosk.ui.LocationPicker
import com.vision.kiosk.ui.SystemUi
import com.vision.kiosk.ui.ThemePreview
import com.vision.kiosk.ui.ThemeRes
import com.vision.kiosk.ui.WrapLayout
import com.vision.kiosk.util.BatteryPowerMath
import com.vision.kiosk.util.BatteryPowerMonitor
import com.vision.kiosk.util.NightModeHelper
import com.vision.kiosk.util.NightModeHelper.ManualOverride
import java.util.Calendar
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * Ayarlar: solda bölüm listesi (güncel değerleriyle), sağda yalnız seçili bölüm.
 * Her değişiklik anında kaydedilir; metin alanları Tamam / Vazgeç penceresinde düzenlenir.
 * `MediaHostRuntime` attach/detach sayesinde ekran açılıp kapanırken PC bağlantısı kopmaz.
 */
class SettingsActivity : AppCompatActivity() {

    private enum class Section(val title: Int) {
        APPEARANCE(R.string.set_appearance),
        SCREEN(R.string.set_screen),
        INFO(R.string.set_info),
        NOTIFICATIONS(R.string.set_notifications),
        HOMELAB(R.string.set_homelab),
        AI(R.string.set_ai),
        PCS(R.string.set_pcs),
        SYSTEM(R.string.set_system)
    }

    private lateinit var binding: ActivitySettingsBinding
    private lateinit var prefs: VisionPrefs
    private lateinit var aiStore: AiProfileStore
    private lateinit var batteryMonitor: BatteryPowerMonitor

    private var section = Section.APPEARANCE
    private var testStatus: Pair<String, Int>? = null

    private enum class SubPage { MARKET_ADD, AI_MORE, LOCATION }

    private var subPage: SubPage? = null
    private val lanScanner = LanScanner()
    private var lanServices: List<LanService>? = null
    private var scanning = false
    private var models: List<String>? = null
    private var modelsError: String? = null
    private var modelsKey: String? = null
    private val symbolSearch = SymbolSearch()
    private val bistList by lazy { BistList(this) }
    private var searchJob: Job? = null
    private var searchQuery = ""
    private var searchHits: List<SymbolHit> = emptyList()
    private var searchMessage: String? = null

    private val quickSymbols = listOf(
        "XU100.IS" to "BIST 100", "XU030.IS" to "BIST 30", "BTC-USD" to "Bitcoin", "ETH-USD" to "Ethereum",
        "SOL-USD" to "Solana", "XRP-USD" to "XRP", "BNB-USD" to "BNB", "AVAX-USD" to "Avalanche"
    )

    // Adresler /v1 olmadan; istemci kendisi ekler.
    private val cloudProviders = listOf(
        "OpenAI" to "https://api.openai.com",
        "OpenRouter" to "https://openrouter.ai/api",
        "Groq" to "https://api.groq.com/openai"
    )

    private val subPageBack = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = openSubPage(null)
    }

    private val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val testApi = HomelabApiClient()
    private val aiTestClient = OpenAiChatClient()
    private val mediaListener = object : MediaHostRuntime.Listener {
        override fun onConnectedPcsChanged(pcs: List<ConnectedPcInfo>) {
            if (section == Section.PCS) render()
        }
    }

    private val legacyThemes = listOf(
        VisionTheme.OBSIDIAN, VisionTheme.WARM_STUDIO,
        VisionTheme.CLASSIC_MIRROR, VisionTheme.CYBER_TERMINAL
    )

    private lateinit var createdTheme: VisionTheme
    private var createdNightActive: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        prefs = VisionPrefs.get(this)
        createdTheme = ActiveTheme.of(prefs)
        createdNightActive = isNightActive()
        setTheme(if (createdNightActive) R.style.Theme_Vision_Night else createdTheme.styleRes)
        super.onCreate(savedInstanceState)
        SystemUi.applyOrientation(this, prefs.isFlipped180)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        aiStore = AiProfileStore.fromPrefs(prefs)
        batteryMonitor = BatteryPowerMonitor(this) { if (section == Section.SYSTEM) render() }
        section = savedInstanceState?.getString("section")?.let { Section.valueOf(it) }
            ?: Section.APPEARANCE

        subPage = savedInstanceState?.getString("subPage")?.let { SubPage.valueOf(it) }
        onBackPressedDispatcher.addCallback(this, subPageBack)

        setupRail()
        render()
        applyMonospaceRecursive(binding.root)
        applyNightBrightness()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("section", section.name)
        outState.putString("subPage", subPage?.name)
    }

    override fun onStart() {
        super.onStart()
        MediaHostRuntime.attach(this, prefs, mediaListener)
        batteryMonitor.start()
        render()
    }

    override fun onResume() {
        super.onResume()
        // Kurulum ekranından dönüşte stil veya gece durumu değişmiş olabilir.
        if (ActiveTheme.of(prefs) != createdTheme || isNightActive() != createdNightActive) {
            recreate()
            return
        }
        SystemUi.applyImmersive(this)
        SystemUi.applyOrientation(this, prefs.isFlipped180)
        applyNightBrightness()
        // Android izin ekranından dönüşte "Açık/Kapalı" güncellensin.
        if (section == Section.NOTIFICATIONS) {
            render()
            renderSectionList()
        }
    }

    override fun onStop() {
        super.onStop()
        batteryMonitor.stop()
        MediaHostRuntime.detach(mediaListener)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) SystemUi.applyImmersive(this)
    }

    override fun onDestroy() {
        batteryMonitor.stop()
        testScope.cancel()
        super.onDestroy()
    }

    private fun setupRail() {
        val targets = mapOf(
            binding.railMirrorTab to ScreenMode.MAGIC_MIRROR,
            binding.railInfoTab to ScreenMode.INFO_PANEL,
            binding.railAiTab to ScreenMode.AI,
            binding.railPcTab to ScreenMode.PC_MEDIA,
            binding.railMonitorTab to ScreenMode.DASHBOARD,
            binding.railAppsTab to ScreenMode.APPS
        )
        for ((view, mode) in targets) {
            ThemeRes.applyClipToOutline(view)
            view.setOnClickListener {
                prefs.lastScreenMode = mode
                MainActivity.requestedMode = mode
                finish()
            }
        }
        ThemeRes.applyClipToOutline(binding.railSettingsTab)
        binding.railSettingsTab.setOnClickListener { finish() }
    }

    // ------------------------------------------------------------------ çizim

    private fun openSubPage(page: SubPage?) {
        subPage = page
        testStatus = null
        searchJob?.cancel()
        searchQuery = ""
        searchHits = emptyList()
        searchMessage = null
        binding.contentScroll.scrollTo(0, 0)
        render()
    }

    private fun render() {
        subPageBack.isEnabled = subPage != null
        renderSectionList()
        binding.content.removeAllViews()
        val title = when (subPage) {
            SubPage.MARKET_ADD -> "‹ " + getString(R.string.set_market_add_title)
            SubPage.AI_MORE -> "‹ " + getString(R.string.set_ai_more)
            SubPage.LOCATION -> "‹ " + getString(R.string.set_city)
            null -> getString(section.title)
        }
        binding.content.addView(
            text(title, R.style.TextAppearance_Vision_Title, R.attr.visionTextMuted).apply {
                isAccessibilityHeading = true
                setPadding(0, 0, 0, dp(14))
                if (subPage != null) {
                    minHeight = dp(48)
                    isClickable = true
                    isFocusable = true
                    ThemeRes.applyInteractiveForeground(this)
                    setOnClickListener { openSubPage(null) }
                }
            }
        )
        when (section) {
            Section.APPEARANCE -> renderAppearance()
            Section.SCREEN -> renderScreen()
            Section.INFO -> renderInfo()
            Section.NOTIFICATIONS -> renderNotificationSettings()
            Section.HOMELAB -> renderHomelab()
            Section.AI -> renderAi()
            Section.PCS -> renderPcs()
            Section.SYSTEM -> renderSystem()
        }
        applyMonospaceRecursive(binding.content)
    }

    private fun renderSectionList() {
        binding.sectionList.removeAllViews()
        for (item in Section.entries) {
            val active = item == section
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                minimumHeight = dp(50)
                isClickable = true
                isFocusable = true
                isSelected = active
                ThemeRes.applyInteractiveForeground(this)
                setOnClickListener {
                    if (section != item || subPage != null) {
                        section = item
                        openSubPage(null)
                    }
                }
            }
            row.addView(
                View(this).apply {
                    setBackgroundColor(if (active) color(R.attr.visionAccent) else Color.TRANSPARENT)
                },
                LinearLayout.LayoutParams(dp(2), MATCH_PARENT)
            )
            val labels = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(4), 0, dp(4))
            }
            labels.addView(
                text(
                    getString(item.title), R.style.TextAppearance_Vision_Body,
                    if (active) R.attr.visionTextPrimary else R.attr.visionTextMuted
                )
            )
            labels.addView(
                text(summary(item), R.style.TextAppearance_Vision_Caption, R.attr.visionTextMuted).apply {
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                }
            )
            row.addView(labels, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
            binding.sectionList.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        applyMonospaceRecursive(binding.sectionList)
    }

    private fun summary(item: Section): String = when (item) {
        Section.APPEARANCE ->
            if (isThemeAuto() && !ActiveTheme.isPicked(prefs)) getString(R.string.set_auto_summary_fmt, themeName(ActiveTheme.of(prefs)))
            else themeName(prefs.theme)
        Section.SCREEN ->
            if (prefs.nightModeScheduleEnabled) {
                "${NightModeHelper.formatMinutes(prefs.nightStartMinutes)} – " +
                    NightModeHelper.formatMinutes(prefs.nightEndMinutes)
            } else getString(R.string.set_off)
        Section.INFO -> placeName()
        Section.NOTIFICATIONS -> getString(
            if (TabletWorkNotifications.hasAccess(this)) R.string.set_work_notif_on else R.string.set_off
        )
        Section.HOMELAB ->
            prefs.homelabBaseUrl.ifBlank { getString(R.string.set_url_missing) }
        Section.AI -> aiStore.getActiveProfile().name
        Section.PCS -> pairedCount().let {
            if (it == 0) getString(R.string.set_no_pcs) else getString(R.string.set_pc_count_fmt, it)
        }
        Section.SYSTEM -> "${getString(R.string.set_version)} ${BuildConfig.VERSION_NAME}"
    }

    // ------------------------------------------------------------ görünüm

    private fun themeName(theme: VisionTheme): String = getString(ThemePreview.nameOf(theme))

    private fun isThemeAuto() = prefs.autoThemeDayNight || prefs.autoThemeWeather

    /** Bir stile dokunmak onu gösterir; otomatik geçiş anahtarları açık kalır. */
    private fun selectTheme(theme: VisionTheme) {
        if (prefs.theme == theme && !isThemeAuto()) return
        ActiveTheme.pick(prefs, theme)
        refreshTheme()
    }

    /** Geçerli stil değiştiyse ekranı yeniden kurar, değilse yalnız tazeler. */
    private fun refreshTheme() {
        if (ActiveTheme.of(prefs) != createdTheme) recreate() else render()
    }

    private fun renderAutoThemes() {
        addSection(getString(R.string.set_auto_themes), divider = false)
        val data = PrefsWeatherCache(prefs).load()
        val sunrise = data?.sunriseMinutes?.takeIf { it >= 0 } ?: ThemeSchedule.DEFAULT_SUNRISE
        val sunset = data?.sunsetMinutes?.takeIf { it >= 0 } ?: ThemeSchedule.DEFAULT_SUNSET
        addAutoSwitch(
            getString(R.string.set_auto_day),
            getString(
                R.string.set_auto_day_desc_fmt,
                NightModeHelper.formatMinutes(sunrise), NightModeHelper.formatMinutes(sunset)
            ),
            prefs.autoThemeDayNight
        ) { prefs.autoThemeDayNight = it }
        if (prefs.autoThemeDayNight) {
            addThemeChoice(R.string.set_auto_day_theme, prefs.dayTheme) { prefs.dayTheme = it!! }
            addThemeChoice(R.string.set_auto_evening_theme, prefs.eveningTheme) { prefs.eveningTheme = it!! }
        }
        addAutoSwitch(
            getString(R.string.set_auto_weather),
            getString(R.string.set_auto_weather_desc),
            prefs.autoThemeWeather
        ) { prefs.autoThemeWeather = it }
        if (prefs.autoThemeWeather) {
            val labels = mapOf(
                WeatherGroup.CLEAR to R.string.set_auto_clear,
                WeatherGroup.CLOUDY to R.string.set_auto_cloudy,
                WeatherGroup.RAIN to R.string.set_auto_rain,
                WeatherGroup.SNOW to R.string.set_auto_snow
            )
            for ((group, label) in labels) {
                addThemeChoice(label, prefs.weatherTheme(group), allowNone = true) {
                    prefs.setWeatherTheme(group, it)
                }
            }
        }
        if (isThemeAuto()) {
            binding.content.addView(
                text(getString(R.string.set_auto_note), R.style.TextAppearance_Vision_Label, R.attr.visionTextMuted).apply {
                    setPadding(0, dp(8), 0, 0)
                }
            )
        }
    }

    private fun addAutoSwitch(title: String, subtitle: String, on: Boolean, save: (Boolean) -> Unit) {
        val toggle = SwitchCompat(this).apply {
            isChecked = on
            contentDescription = title
            setOnCheckedChangeListener { _, checked ->
                save(checked)
                ActiveTheme.clearPick(prefs)
                refreshTheme()
            }
        }
        addRow(title, subtitle, toggle) { toggle.toggle() }
    }

    private fun addThemeChoice(
        label: Int,
        current: VisionTheme?,
        allowNone: Boolean = false,
        save: (VisionTheme?) -> Unit
    ) {
        val options: List<VisionTheme?> =
            (if (allowNone) listOf(null) else emptyList()) + VisionTheme.entries
        fun name(theme: VisionTheme?) = theme?.let(::themeName) ?: getString(R.string.set_auto_keep)
        addRow(getString(label), value = value(name(current), chevron = true), indent = dp(16)) {
            pickOne(label, options.map(::name), options.indexOf(current)) {
                save(options[it])
                ActiveTheme.clearPick(prefs)
                if (ActiveTheme.of(prefs) != createdTheme) recreate()
            }
        }
    }

    private fun renderAppearance() {
        val main = listOf(
            VisionTheme.PAPER, VisionTheme.IVORY, VisionTheme.MOON,
            VisionTheme.EMBER, VisionTheme.DUNE, VisionTheme.POSTER, VisionTheme.DIAL, VisionTheme.BOARD, VisionTheme.WORDS
        )
        renderAutoThemes()
        addSection(getString(R.string.set_modern_themes))
        addThemeRows(main)
        addSection(getString(R.string.set_rich_themes))
        addThemeRows(listOf(VisionTheme.ORBIT, VisionTheme.AURORA, VisionTheme.RAIN, VisionTheme.SNOW))

        addSection(getString(R.string.set_legacy_themes))
        addThemeRows(legacyThemes)

        addSection(getString(R.string.set_app_icon))
        binding.content.addView(AppIconRow.create(this) { render() })
        binding.content.addView(
            text(getString(R.string.set_app_icon_note), R.style.TextAppearance_Vision_Label, R.attr.visionTextMuted).apply {
                setPadding(0, dp(8), 0, 0)
            }
        )
    }

    private fun addThemeRows(themes: List<VisionTheme>) {
        themes.chunked(4).forEach { line ->
            val previews = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (index in 0 until 4) {
                val view = line.getOrNull(index)?.let { themePreview(it) } ?: View(this)
                previews.addView(
                    view,
                    LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                        if (index > 0) marginStart = dp(16)
                    }
                )
            }
            binding.content.addView(previews)
        }
    }

    private fun themePreview(theme: VisionTheme): View = ThemePreview.create(
        this, theme, themeName(theme), theme == ActiveTheme.of(prefs)
    ) { selectTheme(theme) }

    // ------------------------------------------------------------ ekran ve gece

    private fun renderScreen() {
        val toggle = SwitchCompat(this).apply {
            isChecked = prefs.nightModeScheduleEnabled
            contentDescription = getString(R.string.set_night)
            setOnCheckedChangeListener { _, checked ->
                prefs.nightModeScheduleEnabled = checked
                if (isNightActive() != createdNightActive) {
                    recreate()
                    return@setOnCheckedChangeListener
                }
                applyNightBrightness()
                renderSectionList()
            }
        }
        addRow(getString(R.string.set_night), getString(R.string.set_night_desc), toggle) {
            toggle.toggle()
        }
        addRow(
            getString(R.string.night_start),
            value = value(NightModeHelper.formatMinutes(prefs.nightStartMinutes), chevron = true)
        ) {
            pickTime(prefs.nightStartMinutes) { prefs.nightStartMinutes = it }
        }
        addRow(
            getString(R.string.night_end),
            value = value(NightModeHelper.formatMinutes(prefs.nightEndMinutes), chevron = true)
        ) {
            pickTime(prefs.nightEndMinutes) { prefs.nightEndMinutes = it }
        }
        addRow(
            getString(R.string.set_idle),
            getString(R.string.set_idle_desc),
            choices(
                listOf(0 to getString(R.string.set_off)) +
                    listOf(5, 15, 30, 60, 90, 120).map { it to it.toString() },
                prefs.idleEcoTimeoutMin,
                getString(R.string.set_minutes)
            ) { prefs.idleEcoTimeoutMin = it }
        )
    }

    private fun pickTime(minutes: Int, save: (Int) -> Unit) {
        TimePickerDialog(
            this,
            ThemeRes.dialogThemeRes(this, isNightActive()),
            { _, hour, minute ->
                save(hour * 60 + minute)
                if (isNightActive() != createdNightActive) {
                    recreate()
                    return@TimePickerDialog
                }
                applyNightBrightness()
                render()
            },
            minutes / 60,
            minutes % 60,
            true
        ).show()
    }

    // ------------------------------------------------------------ hava ve piyasa

    private fun renderInfo() {
        if (subPage == SubPage.MARKET_ADD) {
            renderMarketAdd()
            return
        }
        if (subPage == SubPage.LOCATION) {
            renderLocation()
            return
        }
        addRow(getString(R.string.set_city), value = value(placeName(), chevron = true)) {
            openSubPage(SubPage.LOCATION)
        }

        addHeading(getString(R.string.set_market_shown))
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val symbols = watchlist()
        var focusTargetView: View? = null
        val pendingSymbol = pendingMarketFocusSymbol
        val pendingTarget = pendingMarketFocusTarget
        pendingMarketFocusSymbol = null
        pendingMarketFocusTarget = null
        symbols.forEachIndexed { index, symbol ->
            val built = marketRow(list, symbol, index, symbols.size)
            list.addView(built.row)
            if (symbol == pendingSymbol) {
                focusTargetView = when (pendingTarget) {
                    MarketFocusTarget.MOVE_UP -> built.upButton.takeIf { it.isEnabled } ?: built.row
                    MarketFocusTarget.MOVE_DOWN -> built.downButton.takeIf { it.isEnabled } ?: built.row
                    MarketFocusTarget.ROW, null -> built.row
                }
            }
        }
        binding.content.addView(list, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        focusTargetView?.let { target ->
            binding.content.post {
                target.requestFocus()
                target.sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_FOCUSED)
            }
        }
        addAction(getString(R.string.set_market_add), R.attr.visionAccent) { openSubPage(SubPage.MARKET_ADD) }
    }

    // ------------------------------------------------------------ bildirimler

    private fun renderNotificationSettings() {
        addHeading(getString(R.string.set_work_notif))
        val access = TabletWorkNotifications.hasAccess(this)
        addRow(
            getString(R.string.set_work_notif_access),
            getString(R.string.set_work_notif_access_desc),
            value = value(getString(if (access) R.string.set_work_notif_on else R.string.set_off), chevron = true)
        ) {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        val hide = SwitchCompat(this).apply {
            isChecked = prefs.hideWorkNotificationText
            contentDescription = getString(R.string.set_work_notif_hide)
            setOnCheckedChangeListener { _, checked -> prefs.hideWorkNotificationText = checked }
        }
        addRow(getString(R.string.set_work_notif_hide), getString(R.string.set_work_notif_hide_desc), hide) {
            hide.toggle()
        }
        renderWorkHours()
    }

    private fun renderWorkHours() {
        addHeading(getString(R.string.set_work_hours))
        val toggle = SwitchCompat(this).apply {
            isChecked = prefs.workHoursEnabled
            contentDescription = getString(R.string.set_work_hours_only)
            setOnCheckedChangeListener { _, checked -> prefs.workHoursEnabled = checked }
        }
        addRow(getString(R.string.set_work_hours_only), getString(R.string.set_work_hours_desc), toggle) {
            toggle.toggle()
        }
        addRow(
            getString(R.string.set_work_start),
            value = value(NightModeHelper.formatMinutes(prefs.workStartMinutes), chevron = true)
        ) {
            pickTime(prefs.workStartMinutes) { prefs.workStartMinutes = it }
        }
        addRow(
            getString(R.string.set_work_end),
            value = value(NightModeHelper.formatMinutes(prefs.workEndMinutes), chevron = true)
        ) {
            pickTime(prefs.workEndMinutes) { prefs.workEndMinutes = it }
        }
    }

    private fun placeName(): String =
        if (prefs.provinceName.isEmpty() || prefs.provinceName == prefs.cityName) prefs.cityName
        else "${prefs.cityName} · ${prefs.provinceName}"

    private fun renderLocation() {
        LocationPicker(this, prefs.provinceName, prefs.cityName) {
            prefs.setPlace(it)
            openSubPage(null)
        }.attach(binding.content)
        // Listede olmayan bir yer için enlem ve boylam.
        addHeading(getString(R.string.custom_location))
        addCoordinateRow(R.string.label_latitude, prefs.latitude, 90.0) { prefs.latitude = it }
        addCoordinateRow(R.string.label_longitude, prefs.longitude, 180.0) { prefs.longitude = it }
    }

    private fun addCoordinateRow(label: Int, current: Double, limit: Double, save: (Double) -> Unit) {
        val formatted = String.format(Locale.US, "%.4f", current)
        addRow(getString(label), value = value(formatted, chevron = true)) {
            editText(
                getString(label),
                formatted,
                inputType = InputType.TYPE_CLASS_NUMBER or
                    InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED
            ) { raw ->
                val number = raw.trim().replace(',', '.').toDoubleOrNull()
                if (number == null || number !in -limit..limit) {
                    toast(R.string.set_bad_coord)
                    false
                } else {
                    save(number)
                    prefs.cityName = getString(R.string.custom_location)
                    prefs.provinceName = ""
                    true
                }
            }
        }
    }

    private fun watchlist(): List<String> = MarketClient.parseWatchlist(prefs.marketWatchlistJson)

    private fun saveWatchlist(symbols: List<String>) {
        prefs.marketWatchlistJson = JSONArray(symbols).toString()
    }

    private fun marketNames(): JSONObject = try {
        JSONObject(prefs.marketNamesJson)
    } catch (_: Exception) {
        JSONObject()
    }

    private fun quickName(symbol: String): String? = quickSymbols.firstOrNull { it.first == symbol }?.second

    private fun symbolTitle(symbol: String): String =
        quickName(symbol)
            ?: marketNames().optString(symbol, "").ifBlank { MarketClient.displayNameFor(symbol) }

    private fun symbolDetail(symbol: String): String = when {
        symbol == MarketClient.SYMBOL_GRAM_ALTIN -> "TL"
        symbol.endsWith(".IS") -> "${symbol.removeSuffix(".IS")} · Borsa İstanbul"
        symbol.endsWith("TRY=X") -> "${symbol.removeSuffix("TRY=X")}/TRY"
        else -> symbol
    }

    private enum class MarketFocusTarget { ROW, MOVE_UP, MOVE_DOWN }

    private data class MarketRowViews(
        val row: View,
        val upButton: View,
        val downButton: View
    )

    private var pendingMarketFocusSymbol: String? = null
    private var pendingMarketFocusTarget: MarketFocusTarget? = null

    private fun moveMarketSymbol(symbol: String, delta: Int, focusTarget: MarketFocusTarget): Boolean {
        val updated = reorderMarketSymbols(watchlist(), symbol, delta) ?: return false
        saveWatchlist(updated)
        pendingMarketFocusSymbol = symbol
        pendingMarketFocusTarget = focusTarget
        render()
        return true
    }

    /** Sürükleme tutamağı, ad, kod, yukarı/aşağı taşıma ve çıkarma düğmeleri. */
    @SuppressLint("ClickableViewAccessibility")
    private fun marketRow(list: LinearLayout, symbol: String, index: Int, count: Int): MarketRowViews {
        val title = symbolTitle(symbol)
        val canMoveUp = index > 0
        val canMoveDown = index < count - 1
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isFocusable = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        }
        if (canMoveUp) {
            ViewCompat.addAccessibilityAction(row, getString(R.string.set_market_move_up_fmt, title)) { _, _ ->
                moveMarketSymbol(symbol, -1, MarketFocusTarget.ROW)
            }
        }
        if (canMoveDown) {
            ViewCompat.addAccessibilityAction(row, getString(R.string.set_market_move_down_fmt, title)) { _, _ ->
                moveMarketSymbol(symbol, +1, MarketFocusTarget.ROW)
            }
        }
        val line = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(50)
        }
        val handle = text("≡", R.style.TextAppearance_Vision_Title, R.attr.visionTextMuted).apply {
            gravity = Gravity.CENTER
            contentDescription = getString(R.string.set_market_drag_fmt, title)
        }
        var startY = 0f
        handle.setOnTouchListener { view, event ->
            val from = list.indexOfChild(row)
            val height = row.height.coerceAtLeast(1)
            val to = (from + ((event.rawY - startY) / height).roundToInt()).coerceIn(0, list.childCount - 1)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startY = event.rawY
                    view.parent.requestDisallowInterceptTouchEvent(true)
                    row.setBackgroundColor(color(R.attr.visionDividerColor))
                }
                MotionEvent.ACTION_MOVE -> {
                    row.translationY = event.rawY - startY
                    row.translationZ = dp(2).toFloat()
                    for (i in 0 until list.childCount) {
                        val other = list.getChildAt(i)
                        if (other === row) continue
                        other.translationY = when {
                            i in (from + 1)..to -> -height.toFloat()
                            i in to until from -> height.toFloat()
                            else -> 0f
                        }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (event.actionMasked == MotionEvent.ACTION_UP && to != from) {
                        val symbols = watchlist().toMutableList()
                        symbols.add(to, symbols.removeAt(from))
                        saveWatchlist(symbols)
                    }
                    // Dokunma işlenirken görünümleri silme: silmek CANCEL gönderip bu dinleyiciyi yeniden çağırır.
                    handle.setOnTouchListener(null)
                    binding.content.post { render() }
                }
            }
            true
        }
        line.addView(handle, LinearLayout.LayoutParams(dp(40), dp(50)))
        line.addView(
            text(title, R.style.TextAppearance_Vision_Body, R.attr.visionTextPrimary).apply {
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            },
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        )
        line.addView(
            text(symbolDetail(symbol), R.style.TextAppearance_Vision_Label, R.attr.visionTextMuted),
            LinearLayout.LayoutParams(dp(170), WRAP_CONTENT)
        )
        val btnUp = text("↑", R.style.TextAppearance_Vision_Title, R.attr.visionTextMuted).apply {
            gravity = Gravity.CENTER
            isClickable = canMoveUp
            isFocusable = canMoveUp
            isEnabled = canMoveUp
            alpha = if (canMoveUp) 1f else 0.3f
            contentDescription = getString(R.string.set_market_move_up_fmt, title)
            setOnClickListener { moveMarketSymbol(symbol, -1, MarketFocusTarget.MOVE_UP) }
        }
        val btnDown = text("↓", R.style.TextAppearance_Vision_Title, R.attr.visionTextMuted).apply {
            gravity = Gravity.CENTER
            isClickable = canMoveDown
            isFocusable = canMoveDown
            isEnabled = canMoveDown
            alpha = if (canMoveDown) 1f else 0.3f
            contentDescription = getString(R.string.set_market_move_down_fmt, title)
            setOnClickListener { moveMarketSymbol(symbol, +1, MarketFocusTarget.MOVE_DOWN) }
        }
        line.addView(btnUp, LinearLayout.LayoutParams(dp(40), dp(50)))
        line.addView(btnDown, LinearLayout.LayoutParams(dp(40), dp(50)))
        line.addView(
            text("×", R.style.TextAppearance_Vision_Title, R.attr.visionTextMuted).apply {
                gravity = Gravity.CENTER
                isClickable = true
                isFocusable = true
                contentDescription = getString(R.string.set_market_remove_fmt, title)
                setOnClickListener { removeSymbol(symbol) }
            },
            LinearLayout.LayoutParams(dp(48), dp(50))
        )
        row.addView(line)
        row.addView(
            View(this).apply { setBackgroundColor(color(R.attr.visionDividerColor)) },
            LinearLayout.LayoutParams(MATCH_PARENT, dp(1))
        )
        return MarketRowViews(row, btnUp, btnDown)
    }

    private fun addSymbol(symbol: String, name: String?) {
        val symbols = watchlist()
        if (symbol !in symbols) saveWatchlist(symbols + symbol)
        if (name != null) prefs.marketNamesJson = marketNames().put(symbol, name).toString()
    }

    private fun removeSymbol(symbol: String) {
        val symbols = watchlist() - symbol
        // Boş liste varsayılanları geri getirir; son satır kalsın.
        if (symbols.isEmpty()) {
            toast(R.string.set_market_last)
            return
        }
        saveWatchlist(symbols)
        render()
    }

    private fun renderMarketAdd() {
        val results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val field = EditText(this).apply {
            setText(searchQuery)
            setSelection(text.length)
            setHint(R.string.set_market_search_hint)
            setTextAppearance(R.style.TextAppearance_Vision_Title)
            setTextColor(color(R.attr.visionTextPrimary))
            setHintTextColor(color(R.attr.visionTextMuted))
            backgroundTintList = ColorStateList.valueOf(color(R.attr.visionAccent))
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_ACTION_SEARCH
        }
        field.doAfterTextChanged {
            searchQuery = it.toString()
            searchSymbols(results)
        }
        binding.content.addView(field, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        binding.content.addView(results, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        fillResults(results)

        addHeading(getString(R.string.set_market_common))
        val shown = watchlist()
        val wrap = WrapLayout(this, dp(18))
        for ((symbol, name) in quickSymbols) {
            val on = symbol in shown
            wrap.addView(
                text(if (on) "✓ $name" else name, R.style.TextAppearance_Vision_Body,
                    if (on) R.attr.visionTextPrimary else R.attr.visionTextMuted
                ).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    minHeight = dp(46)
                    minWidth = dp(48)
                    isClickable = true
                    isFocusable = true
                    isSelected = on
                    setOnClickListener {
                        if (on) removeSymbol(symbol) else {
                            addSymbol(symbol, null)
                            render()
                        }
                    }
                }
            )
        }
        binding.content.addView(wrap, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    /** Yazma durunca (400 ms) arar; yalnız sonuç listesini yeniler, klavye kapanmaz. */
    private fun searchSymbols(results: LinearLayout) {
        searchJob?.cancel()
        searchMessage = null
        if (searchQuery.trim().length < 2) {
            searchHits = emptyList()
            fillResults(results)
            return
        }
        searchJob = testScope.launch {
            delay(400)
            val query = searchQuery
            // Türk hisseleri cihazdaki listeden hemen gelir; kripto internetten eklenir.
            val local = bistList.search(query)
            searchHits = local
            fillResults(results)
            val remote = symbolSearch.search(query)
            if (remote is ApiResult.Success) {
                val known = local.map { it.symbol }.toSet()
                searchHits = local + remote.data.filter { it.symbol !in known }
            }
            if (searchHits.isEmpty()) {
                searchMessage = when (remote) {
                    is ApiResult.Success -> getString(R.string.set_market_none)
                    is ApiResult.Error -> remote.message
                    is ApiResult.Offline -> remote.reason
                }
            }
            fillResults(results)
        }
    }

    private fun fillResults(results: LinearLayout) {
        results.removeAllViews()
        searchMessage?.let {
            results.addView(text(it, R.style.TextAppearance_Vision_Label, R.attr.visionTextMuted).apply { setPadding(0, dp(12), 0, 0) })
            return
        }
        val shown = watchlist()
        for (hit in searchHits) {
            val added = hit.symbol in shown
            addRow(
                titleCase(hit.name),
                "${hit.symbol} · ${hit.exchange}",
                text(
                    getString(if (added) R.string.set_market_added else R.string.set_market_add_short),
                    R.style.TextAppearance_Vision_Body, if (added) R.attr.visionTextMuted else R.attr.visionAccent
                ),
                parent = results
            ) {
                if (!added) {
                    addSymbol(hit.symbol, titleCase(hit.name))
                    fillResults(results)
                    renderSectionList()
                }
            }
        }
        applyMonospaceRecursive(results)
    }

    /** "TURK HAVA YOLLARI" -> "Turk Hava Yollari"; karışık harfli adlara dokunmaz. */
    private fun titleCase(name: String): String =
        if (name.any { it.isLowerCase() }) name
        else name.split(' ').joinToString(" ") { word ->
            word.lowercase(Locale.US).replaceFirstChar { it.titlecase(Locale.US) }
        }

    // ------------------------------------------------------------ ağ taraması

    private fun scanNetwork(force: Boolean) {
        if (scanning || (!force && lanServices != null)) return
        scanning = true
        testScope.launch {
            lanServices = lanScanner.scan()
            scanning = false
            refreshNetworkSection()
        }
    }

    /** Tarama bitince yalnız ağ verisi gösteren sayfalar yeniden çizilir. */
    private fun refreshNetworkSection() {
        if (subPage == null && (section == Section.HOMELAB || section == Section.AI)) render()
    }

    private fun found(kind: LanKind): List<LanService> = lanServices.orEmpty().filter { it.kind == kind }

    private fun addFoundHeading() {
        val line = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        line.addView(
            text(getString(R.string.set_found), R.style.TextAppearance_Vision_Label, R.attr.visionTextMuted),
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        )
        line.addView(
            text(
                getString(if (scanning) R.string.set_scanning else R.string.set_rescan), R.style.TextAppearance_Vision_Body,
                if (scanning) R.attr.visionTextMuted else R.attr.visionAccent
            ).apply {
                gravity = Gravity.CENTER_VERTICAL or Gravity.END
                minHeight = dp(44)
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    scanNetwork(force = true)
                    render()
                }
            }
        )
        binding.content.addView(line)
    }

    private fun addFoundRow(title: String, detail: String, selected: Boolean, onClick: () -> Unit) {
        addRow(
            title, detail,
            text(
                getString(if (selected) R.string.set_selected else R.string.set_select), R.style.TextAppearance_Vision_Body,
                if (selected) R.attr.visionAccent else R.attr.visionTextMuted
            ),
            onClick = onClick
        )
    }

    private fun addNothingFound() {
        if (!scanning) {
            binding.content.addView(
                text(getString(R.string.set_found_none), R.style.TextAppearance_Vision_Label, R.attr.visionTextMuted).apply {
                    setPadding(0, dp(4), 0, dp(12))
                }
            )
            divider()
        }
    }

    private fun sameUrl(a: String, b: String): Boolean {
        fun clean(u: String) = u.trim().trimEnd('/').removeSuffix("/v1").removePrefix("http://").lowercase(Locale.US)
        return clean(a) == clean(b)
    }

    // ------------------------------------------------------------ homelab

    private fun renderHomelab() {
        scanNetwork(force = false)
        val url = prefs.homelabBaseUrl
        addFoundHeading()
        val servers = found(LanKind.HOMELAB)
        for (server in servers) {
            val detail = if (server.needsKey) {
                "${server.address} · ${getString(R.string.set_needs_key)}"
            } else server.address
            addFoundRow(server.name, detail, sameUrl(url, server.url)) {
                prefs.homelabBaseUrl = server.url
                testStatus = null
                render()
            }
        }
        if (servers.isEmpty()) addNothingFound()
        val manual = url.isNotBlank() && servers.none { sameUrl(url, it.url) }
        addTextRow(R.string.set_address_manual, if (manual) url else "", InputType.TYPE_TEXT_VARIATION_URI) {
            prefs.homelabBaseUrl = it
            true
        }
        addSecretRow(R.string.set_api_key, prefs.homelabApiKey) { prefs.homelabApiKey = it }
        addRow(
            getString(R.string.set_refresh),
            value = choices(
                listOf(2, 3, 5, 10, 30).map { it to it.toString() },
                prefs.pollIntervalSec,
                getString(R.string.set_seconds)
            ) { prefs.pollIntervalSec = it }
        )
        addRow(
            getString(R.string.set_app_host),
            getString(R.string.set_app_host_desc),
            value(prefs.lowLevelHost, chevron = true)
        ) { pickAppHost() }
        addTestRow { testHomelab() }
    }

    private fun pickAppHost() {
        val current = prefs.lowLevelHost
        val hosts = (listOf(current) + lanServices.orEmpty().map { it.host }).distinct()
        val manual = hosts.size
        pickOne(R.string.set_app_host, hosts + getString(R.string.set_address_manual), 0) { index ->
            if (index < manual) {
                prefs.lowLevelHost = hosts[index]
            } else {
                // Seçim penceresi kapandıktan sonra metin penceresini aç.
                binding.content.post {
                    editText(getString(R.string.set_app_host), current, InputType.TYPE_CLASS_TEXT) {
                        prefs.lowLevelHost = it.trim().ifBlank { VisionPrefs.DEFAULT_LOW_LEVEL_HOST }
                        true
                    }
                }
            }
        }
    }

    private fun testHomelab() {
        showStatus(getString(R.string.test_running), R.attr.visionTextMuted)
        testScope.launch {
            when (val r = testApi.fetchState(prefs.homelabBaseUrl, prefs.homelabApiKey)) {
                is ApiResult.Success -> showStatus(
                    getString(R.string.test_connected_fmt, r.data.services.size), R.attr.visionSuccess
                )
                is ApiResult.Error -> showStatus(
                    if (r.code == 401) getString(R.string.test_http_401)
                    else getString(R.string.test_error_fmt, r.code, r.message),
                    R.attr.visionDanger
                )
                is ApiResult.Offline -> showStatus(r.reason, R.attr.visionWarning)
            }
        }
    }

    private fun showStatus(message: String, colorAttr: Int) {
        testStatus = message to colorAttr
        render()
    }

    // ------------------------------------------------------------ AI

    private fun renderAi() {
        if (subPage == SubPage.AI_MORE) {
            renderAiMore()
            return
        }
        scanNetwork(force = false)
        val profile = aiStore.getActiveProfile()
        loadModels(profile)

        addFoundHeading()
        val servers = found(LanKind.AI)
        for (server in servers) {
            val detail = server.address + " · " +
                if (server.needsKey) getString(R.string.set_needs_key)
                else getString(R.string.set_model_count_fmt, server.models.size)
            addFoundRow(server.name, detail, sameUrl(profile.baseUrl, server.url)) {
                useProvider(server.name, server.url, server.models)
            }
        }
        if (servers.isEmpty()) addNothingFound()
        // Etkin profil ağda değilse (bulut ya da elle adres) o da görünsün.
        if (servers.none { sameUrl(profile.baseUrl, it.url) }) {
            addFoundRow(profile.name, profile.baseUrl, true) { openSubPage(SubPage.AI_MORE) }
        }

        renderModels(profile)
        renderStyle(profile)

        val hermes = found(LanKind.HERMES).firstOrNull { sameUrl(prefs.hermesWebUrl, it.url) }
        addRow(
            getString(R.string.set_hermes_panel),
            if (hermes != null) getString(R.string.set_found_on_lan) else null,
            value(prefs.hermesWebUrl.removePrefix("http://"), chevron = true)
        ) { pickHermes() }
        addRow(getString(R.string.set_ai_more), value = value("", chevron = true)) {
            openSubPage(SubPage.AI_MORE)
        }
    }

    /** Etkin profilin model listesini sunucudan okur (profil başına bir kez). */
    private fun loadModels(profile: AiProfile) {
        val key = "${profile.baseUrl}|${profile.apiKey}"
        if (modelsKey == key) return
        modelsKey = key
        models = null
        modelsError = null
        testScope.launch {
            val result = aiTestClient.fetchModels(profile)
            if (modelsKey != key) return@launch
            when (result) {
                is ApiResult.Success -> {
                    models = result.data
                    val current = aiStore.getActiveProfile()
                    if (current.id == profile.id && current.defaultModel !in result.data) {
                        saveProfile(current.copy(defaultModel = result.data.first()))
                    }
                }
                is ApiResult.Error -> modelsError = result.message
                is ApiResult.Offline -> modelsError = result.reason
            }
            refreshNetworkSection()
        }
    }

    private fun renderModels(profile: AiProfile) {
        addHeading(getString(R.string.set_models_here))
        val list = models
        if (list == null) {
            binding.content.addView(
                text(modelsError ?: getString(R.string.set_models_loading), R.style.TextAppearance_Vision_Label, R.attr.visionTextMuted).apply {
                    setPadding(0, 0, 0, dp(12))
                }
            )
            divider()
        } else if (list.size <= 4 && list.sumOf { it.length } <= 44) {
            binding.content.addView(
                choices(list.map { it to it }, profile.defaultModel) {
                    saveProfile(aiStore.getActiveProfile().copy(defaultModel = it))
                }
            )
            divider()
        } else {
            addRow(getString(R.string.set_model), value = value(profile.defaultModel, chevron = true)) {
                pickOne(R.string.set_model, list, list.indexOf(profile.defaultModel)) {
                    saveProfile(aiStore.getActiveProfile().copy(defaultModel = list[it]))
                }
            }
        }
    }

    private fun renderStyle(profile: AiProfile) {
        val styles = listOf(
            "" to getString(R.string.set_style_default),
            getString(R.string.set_prompt_short) to getString(R.string.set_style_short),
            getString(R.string.set_prompt_homelab) to getString(R.string.set_style_homelab),
            getString(R.string.set_prompt_code) to getString(R.string.set_style_code)
        )
        addHeading(getString(R.string.set_style))
        // Elle yazılmış bir talimat varsa hiçbiri işaretli görünmez.
        binding.content.addView(
            choices(styles, profile.systemPrompt) {
                saveProfile(aiStore.getActiveProfile().copy(systemPrompt = it))
            }
        )
        divider()
    }

    private fun pickHermes() {
        val current = prefs.hermesWebUrl
        val urls = (listOf(current) + found(LanKind.HERMES).map { it.url }).distinctBy { it.trimEnd('/') }
        val names = urls.map { it.removePrefix("http://") } + getString(R.string.set_address_manual)
        pickOne(R.string.set_hermes_panel, names, 0) { index ->
            if (index < urls.size) {
                prefs.hermesWebUrl = urls[index]
            } else {
                binding.content.post {
                    editText(getString(R.string.set_hermes), current, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI) {
                        prefs.hermesWebUrl = it.trim().ifBlank { VisionPrefs.DEFAULT_HERMES_WEB_URL }
                        true
                    }
                }
            }
        }
    }

    /** Aynı adresli profil varsa ona geçer, yoksa oluşturur. */
    private fun useProvider(name: String, url: String, serverModels: List<String> = emptyList()) {
        val existing = aiStore.listProfiles().firstOrNull { sameUrl(it.baseUrl, url) }
        val profile = existing ?: AiProfile(
            id = newProfileId(),
            name = name,
            baseUrl = url,
            defaultModel = serverModels.firstOrNull().orEmpty()
        ).also { aiStore.saveProfile(it) }
        aiStore.setActiveProfile(profile.id)
        testStatus = null
        render()
    }

    private fun newProfileId() = "profile-${UUID.randomUUID().toString().take(8)}"

    private fun renderAiMore() {
        val profiles = aiStore.listProfiles()
        val profile = aiStore.getActiveProfile()

        addHeading(getString(R.string.set_cloud))
        for ((name, url) in cloudProviders) {
            addFoundRow(name, url.removePrefix("https://"), sameUrl(profile.baseUrl, url)) {
                useProvider(name, url)
            }
        }

        addHeading(getString(R.string.set_profile_current))
        addRow(getString(R.string.set_profile), value = value(profile.name, chevron = true)) {
            pickOne(
                R.string.set_profile,
                profiles.map { it.name },
                profiles.indexOfFirst { it.id == profile.id }
            ) {
                aiStore.setActiveProfile(profiles[it].id)
                testStatus = null
            }
        }
        addTextRow(R.string.set_profile_name, profile.name) {
            saveProfile(profile.copy(name = it.trim().ifBlank { "Profil" }))
            true
        }
        addTextRow(
            R.string.set_profile_url, profile.baseUrl, InputType.TYPE_TEXT_VARIATION_URI,
            getString(R.string.set_profile_url_desc)
        ) {
            // Adresi boş profil depoda saklanmaz; boş girişi kabul etme.
            if (it.isBlank()) false else {
                saveProfile(profile.copy(baseUrl = it))
                true
            }
        }
        addSecretRow(R.string.set_api_key, profile.apiKey) { saveProfile(profile.copy(apiKey = it)) }
        addTextRow(R.string.set_profile_model, profile.defaultModel) {
            saveProfile(profile.copy(defaultModel = it))
            true
        }
        addRow(
            getString(R.string.set_profile_prompt),
            value = value(
                getString(if (profile.systemPrompt.isBlank()) R.string.set_empty else R.string.set_entered),
                chevron = true,
                muted = profile.systemPrompt.isBlank()
            )
        ) {
            editText(
                getString(R.string.set_profile_prompt),
                profile.systemPrompt,
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            ) {
                saveProfile(profile.copy(systemPrompt = it))
                true
            }
        }
        addTestRow { testAi() }
        addAction(getString(R.string.ai_profile_add), R.attr.visionAccent) { addProfile() }
        if (profiles.size > 1 && profile.id != AiProfileStore.DEFAULT_PROFILE_ID) {
            addAction(getString(R.string.set_profile_delete), R.attr.visionDanger) {
                confirm(
                    getString(R.string.set_profile_delete),
                    getString(R.string.set_profile_delete_fmt, profile.name),
                    R.string.ai_profile_delete
                ) {
                    aiStore.deleteProfile(profile.id)
                    testStatus = null
                    toast(R.string.ai_profile_deleted)
                    render()
                }
            }
        }
    }

    private fun saveProfile(profile: AiProfile) {
        aiStore.saveProfile(profile)
    }

    private fun addProfile() {
        val profile = AiProfile(
            id = newProfileId(),
            name = "Yeni Sunucu ${aiStore.listProfiles().size + 1}",
            baseUrl = AiProfileStore.DEFAULT_PROFILE_BASE_URL
        )
        aiStore.saveProfile(profile)
        aiStore.setActiveProfile(profile.id)
        testStatus = null
        render()
    }

    private fun testAi() {
        val profile = aiStore.getActiveProfile()
        showStatus(getString(R.string.test_running), R.attr.visionTextMuted)
        testScope.launch {
            val result = aiTestClient.testConnection(profile)
            // Beklerken profil değiştiyse ya da bölümden çıkıldıysa sonucu gösterme.
            if (section != Section.AI || aiStore.getActiveProfile().id != profile.id) return@launch
            when (result) {
                is ApiResult.Success -> {
                    val current = aiStore.getActiveProfile()
                    if (current.defaultModel.isBlank() && result.data.isNotEmpty()) {
                        saveProfile(current.copy(defaultModel = result.data.first()))
                    }
                    showStatus(
                        getString(R.string.ai_profile_test_ok_fmt, result.data.size), R.attr.visionSuccess
                    )
                }
                is ApiResult.Error -> showStatus(
                    getString(R.string.test_error_fmt, result.code, result.message), R.attr.visionDanger
                )
                is ApiResult.Offline -> showStatus(result.reason, R.attr.visionWarning)
            }
        }
    }

    // ------------------------------------------------------------ bilgisayarlar

    private fun pairingManager(): MediaPairingManager =
        MediaHostRuntime.getPairingManager() ?: MediaPairingManager(prefs)

    private fun pairedCount(): Int = pairingManager().pairedDevices().size

    private fun renderPcs() {
        val devices = pairingManager().pairedDevices()
        if (devices.isEmpty()) {
            addRow(getString(R.string.set_no_pcs))
            return
        }
        addHeading(getString(R.string.set_pc_work_desc))
        addHeading(getString(R.string.set_pc_homelab_desc))
        addHeading(getString(R.string.set_pc_single_desc))
        for (device in devices) {
            val switches = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
            switches.addView(featureSwitch(device, PcFeature.WORK, R.string.set_pc_work, device.work))
            switches.addView(
                featureSwitch(device, PcFeature.HOMELAB, R.string.set_pc_homelab, device.homelab),
                LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(32) }
            )
            val connected = MediaHostRuntime.isPcConnected(device.deviceId)
            addRow(
                device.deviceName,
                getString(if (connected) R.string.set_pc_online else R.string.set_pc_offline),
                switches
            )
        }
        addAction(getString(R.string.set_pc_reset), R.attr.visionDanger) {
            confirm(
                getString(R.string.reset_paired_media_title),
                getString(R.string.reset_paired_media_message_fmt, devices.size),
                R.string.reset_paired_media_confirm
            ) {
                MediaHostRuntime.clearPairedDevices()
                MediaPairingManager(prefs).clearPairedDevices()
                toast(R.string.reset_paired_media_done)
                render()
            }
        }
    }

    private fun featureSwitch(device: PairedMediaDevice, feature: PcFeature, label: Int, on: Boolean) =
        SwitchCompat(this).apply {
            text = getString(label)
            textSize = 16f
            setTextColor(color(if (on) R.attr.visionTextPrimary else R.attr.visionTextMuted))
            switchPadding = dp(10)
            minHeight = dp(48)
            isChecked = on
            contentDescription = "${device.deviceName} ${getString(label)}"
            setOnCheckedChangeListener { _, checked ->
                MediaHostRuntime.setPcFeature(prefs, device.deviceId, feature, checked)
                // Öteki bilgisayarın düğmesi de değişmiş olabilir.
                binding.content.post { render() }
            }
        }

    // ------------------------------------------------------------ sistem

    private fun renderSystem() {
        addRow(getString(R.string.set_android), value = value("", chevron = true)) {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }
        addRow(getString(R.string.set_launcher), value = value("", chevron = true)) {
            try {
                startActivity(Intent(Settings.ACTION_HOME_SETTINGS))
            } catch (e: Exception) {
                toast(R.string.launcher_fallback)
                startActivity(Intent(Settings.ACTION_SETTINGS))
            }
        }
        addRow(getString(R.string.set_run_setup), value = value("", chevron = true)) {
            startActivity(Intent(this, SetupActivity::class.java))
        }
        val memory = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }
        val dm = resources.displayMetrics
        addRow(getString(R.string.set_version), value = value(BuildConfig.VERSION_NAME, muted = true))
        addRow(getString(R.string.set_location_data), value = value("GeoNames · CC BY 4.0", muted = true))
        addRow(
            getString(R.string.set_display),
            value = value(
                "${dm.widthPixels}×${dm.heightPixels} px · ${dm.densityDpi} dpi", muted = true
            )
        )
        addRow(getString(R.string.set_memory), value = value("${memory.totalPss / 1024} MB", muted = true))
        batteryMonitor.latestSnapshot()?.let {
            val temp = String.format(Locale.US, "%.1f°C", it.tempC)
            addRow(
                getString(R.string.set_battery),
                value = value(
                    "%${it.percent} · ${BatteryPowerMath.formatSignedWatts(it.netWatts)} · " +
                        "${it.pluggedSource} · $temp",
                    muted = true
                )
            )
        }
    }

    // ------------------------------------------------------------ yapı taşları

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()

    private fun color(attr: Int): Int = ThemeRes.color(this, attr)

    private fun text(content: String, @androidx.annotation.StyleRes appearanceRes: Int, colorAttr: Int): TextView =
        TextView(this).apply {
            text = content
            setTextAppearance(appearanceRes)
            setTextColor(color(colorAttr))
        }

    private fun underline(active: Boolean): View = View(this).apply {
        setBackgroundColor(if (active) color(R.attr.visionAccent) else Color.TRANSPARENT)
    }

    private fun value(content: String, chevron: Boolean = false, muted: Boolean = false): View {
        val box = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        if (content.isNotEmpty()) {
            box.addView(
                text(content, R.style.TextAppearance_Vision_Body, if (muted) R.attr.visionTextMuted else R.attr.visionTextPrimary).apply {
                    maxLines = 1
                    maxWidth = dp(260)
                    ellipsize = android.text.TextUtils.TruncateAt.END
                }
            )
        }
        if (chevron) {
            box.addView(
                text("›", R.style.TextAppearance_Vision_Title, R.attr.visionTextMuted).apply { setPadding(dp(12), 0, 0, dp(3)) }
            )
        }
        return box
    }

    private fun divider(parent: LinearLayout = binding.content) {
        parent.addView(
            View(this).apply { setBackgroundColor(color(R.attr.visionDividerColor)) },
            LinearLayout.LayoutParams(MATCH_PARENT, dp(1))
        )
    }

    private fun addRow(
        title: String,
        subtitle: String? = null,
        value: View? = null,
        topMargin: Int = 0,
        indent: Int = 0,
        parent: LinearLayout = binding.content,
        onClick: (() -> Unit)? = null
    ) {
        val row = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(60)
            setPadding(indent, dp(6), 0, dp(6))
            if (onClick != null) {
                isClickable = true
                isFocusable = true
                ThemeRes.applyInteractiveForeground(this)
                setOnClickListener { onClick() }
            }
        }
        val labels = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        labels.addView(text(title, R.style.TextAppearance_Vision_Body, R.attr.visionTextPrimary))
        if (!subtitle.isNullOrEmpty()) {
            labels.addView(
                text(subtitle, R.style.TextAppearance_Vision_Caption, R.attr.visionTextMuted).apply {
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                }
            )
        }
        row.addView(
            labels,
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = dp(16) }
        )
        value?.let { row.addView(it) }
        parent.addView(
            row,
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { this.topMargin = topMargin }
        )
        divider(parent)
    }

    private fun addHeading(label: String) {
        binding.content.addView(
            text(label, R.style.TextAppearance_Vision_Label, R.attr.visionTextMuted).apply {
                isAccessibilityHeading = true
                setPadding(0, dp(16), 0, dp(6))
            }
        )
    }

    /** Görünüm'deki ana bölümler: tam genişlikte çizgi ve büyük başlık. */
    private fun addSection(label: String, divider: Boolean = true) {
        if (divider) {
            binding.content.addView(
                View(this).apply { setBackgroundColor(ThemeRes.color(context, R.attr.visionTextMuted)) },
                LinearLayout.LayoutParams(MATCH_PARENT, dp(1)).apply { topMargin = dp(28) }
            )
        }
        binding.content.addView(
            text(label, R.style.TextAppearance_Vision_Title, R.attr.visionTextPrimary).apply {
                isAccessibilityHeading = true
                setPadding(0, dp(if (divider) 18 else 8), 0, dp(12))
            }
        )
    }

    private fun addTextRow(
        label: Int,
        current: String,
        variation: Int = 0,
        subtitle: String? = null,
        save: (String) -> Boolean
    ) {
        val empty = current.isBlank()
        addRow(
            getString(label),
            subtitle,
            value(if (empty) getString(R.string.set_empty) else current, chevron = true, muted = empty)
        ) {
            editText(getString(label), current, InputType.TYPE_CLASS_TEXT or variation, save = save)
        }
    }

    private fun addSecretRow(label: Int, current: String, save: (String) -> Unit) {
        val empty = current.isBlank()
        addRow(
            getString(label),
            value = value(
                if (empty) getString(R.string.set_empty) else "••••••••",
                chevron = true,
                muted = empty
            )
        ) {
            editText(
                getString(label),
                current,
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
                secret = true
            ) {
                save(it.trim())
                true
            }
        }
    }

    /** Alt çizgili yatay seçim; dokunulan değer hemen kaydedilir. */
    private fun <T> choices(
        options: List<Pair<T, String>>,
        selected: T,
        unit: String? = null,
        save: (T) -> Unit
    ): View {
        val box = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        for ((key, label) in options) {
            val active = key == selected
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                isClickable = true
                isFocusable = true
                isSelected = active
                ThemeRes.applyInteractiveForeground(this)
                setOnClickListener {
                    save(key)
                    render()
                }
            }
            item.addView(
                text(
                    label, R.style.TextAppearance_Vision_Body,
                    if (active) R.attr.visionTextPrimary else R.attr.visionTextMuted
                ).apply {
                    gravity = Gravity.CENTER
                    minWidth = dp(48)
                    setPadding(dp(8), 0, dp(8), 0)
                },
                LinearLayout.LayoutParams(WRAP_CONTENT, dp(46))
            )
            item.addView(underline(active), LinearLayout.LayoutParams(MATCH_PARENT, dp(2)))
            box.addView(item, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }
        unit?.let {
            box.addView(text(it, R.style.TextAppearance_Vision_Label, R.attr.visionTextMuted).apply { setPadding(dp(10), 0, 0, 0) })
        }
        return box
    }

    private fun addAction(label: String, colorAttr: Int, onClick: () -> Unit) {
        binding.content.addView(
            text(label, R.style.TextAppearance_Vision_Body, colorAttr).apply {
                gravity = Gravity.CENTER_VERTICAL
                minHeight = dp(52)
                isClickable = true
                isFocusable = true
                ThemeRes.applyInteractiveForeground(this)
                setOnClickListener { onClick() }
            },
            LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)
        )
    }

    private fun addTestRow(run: () -> Unit) {
        addAction(getString(R.string.set_test), R.attr.visionAccent, run)
        testStatus?.let { (message, colorAttr) ->
            binding.content.addView(
                text(message, R.style.TextAppearance_Vision_Label, colorAttr).apply {
                    accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                }
            )
        }
    }

    // ------------------------------------------------------------ pencereler

    private fun dialog(): AlertDialog.Builder =
        AlertDialog.Builder(this, ThemeRes.dialogThemeRes(this, isNightActive()))

    /** [save] false dönerse pencere açık kalır. */
    private fun editText(
        title: String,
        current: String,
        inputType: Int = InputType.TYPE_CLASS_TEXT,
        hint: String? = null,
        secret: Boolean = false,
        save: (String) -> Boolean
    ) {
        val builder = dialog().setTitle(title)
        val field = EditText(builder.context).apply {
            this.inputType = inputType
            this.hint = hint
            setText(current)
            setSelection(text.length)
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
            if (inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE != 0) maxLines = 4
        }
        val box = LinearLayout(builder.context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(4), dp(20), 0)
            addView(field, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        if (secret) {
            box.addView(
                CheckBox(builder.context).apply {
                    setText(R.string.set_show)
                    setOnCheckedChangeListener { _, shown ->
                        field.inputType = InputType.TYPE_CLASS_TEXT or
                            if (shown) InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                            else InputType.TYPE_TEXT_VARIATION_PASSWORD
                        field.setSelection(field.text.length)
                    }
                }
            )
        }
        val alert = builder
            .setView(FrameLayout(builder.context).apply { addView(box) })
            .setPositiveButton(R.string.set_ok, null)
            .setNegativeButton(R.string.set_dismiss, null)
            .create()
        // Klavye açılınca pencere yukarıda kalsın, düğmeler örtülmesin.
        alert.window?.setSoftInputMode(
            WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE or
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        )
        alert.show()
        sentenceCaseButtons(alert)
        alert.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            if (save(field.text.toString())) {
                testStatus = null
                alert.dismiss()
                render()
            }
        }
        field.requestFocus()
    }

    /** Pencere düğmeleri BÜYÜK HARF olmasın. */
    private fun sentenceCaseButtons(alert: AlertDialog) {
        listOf(AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE)
            .forEach { alert.getButton(it)?.isAllCaps = false }
    }

    private fun pickOne(title: Int, names: List<String>, current: Int, save: (Int) -> Unit) {
        dialog()
            .setTitle(title)
            .setSingleChoiceItems(names.toTypedArray(), current) { alert, index ->
                save(index)
                alert.dismiss()
                render()
            }
            .setNegativeButton(R.string.set_dismiss, null)
            .show()
            .also(::sentenceCaseButtons)
    }

    private fun confirm(title: String, message: String, action: Int, run: () -> Unit) {
        dialog()
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(action) { _, _ -> run() }
            .setNegativeButton(R.string.set_dismiss, null)
            .show()
            .also(::sentenceCaseButtons)
    }

    private fun toast(message: Int) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    // ------------------------------------------------------------------- gece

    private fun isNightActive(): Boolean {
        val fromMain = intent?.getBooleanExtra(MainActivity.EXTRA_NIGHT_ACTIVE, false) ?: false
        val c = Calendar.getInstance()
        val nowMinutes = c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE)
        val scheduled = NightModeHelper.evaluate(
            prefs.nightModeScheduleEnabled,
            prefs.nightStartMinutes,
            prefs.nightEndMinutes,
            nowMinutes,
            ManualOverride.NONE
        ).isActive
        return fromMain || scheduled
    }

    private fun applyNightBrightness() {
        val lp = window.attributes
        lp.screenBrightness =
            if (isNightActive()) NightModeHelper.NIGHT_BRIGHTNESS else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        window.attributes = lp
    }

    private fun applyMonospaceRecursive(view: View) {
        if (!ThemeRes.bool(this, R.attr.visionIsMonospace)) return
        if (view is TextView) view.typeface = Typeface.MONOSPACE
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                applyMonospaceRecursive(view.getChildAt(i))
            }
        }
    }

    companion object {
        fun reorderMarketSymbols(symbols: List<String>, symbol: String, delta: Int): List<String>? {
            if (delta == 0) return null
            val from = symbols.indexOf(symbol)
            if (from < 0) return null
            val to = from + delta
            if (to !in symbols.indices) return null
            val copy = symbols.toMutableList()
            copy.add(to, copy.removeAt(from))
            return copy
        }
    }
}
