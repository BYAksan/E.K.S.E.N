package com.vision.kiosk

import android.Manifest
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.util.TypedValue
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.webkit.WebView
import android.widget.AbsSeekBar
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.vision.kiosk.data.ApiResult
import com.vision.kiosk.data.HomelabApiClient
import com.vision.kiosk.data.HomelabPoller
import com.vision.kiosk.data.OpenMeteoClient
import com.vision.kiosk.data.PrefsWeatherCache
import com.vision.kiosk.data.VisionPrefs
import com.vision.kiosk.data.WeatherIconCategory
import com.vision.kiosk.data.WeatherResult
import com.vision.kiosk.data.WmoCodeMapper
import com.vision.kiosk.databinding.ActivityMainBinding
import com.vision.kiosk.databinding.ItemActionBinding
import com.vision.kiosk.databinding.ItemNotificationBinding
import com.vision.kiosk.databinding.ItemRowGroupBinding
import com.vision.kiosk.databinding.ItemTodoBinding
import com.vision.kiosk.media.MediaHostRuntime
import com.vision.kiosk.media.MediaSessionSelector
import com.vision.kiosk.model.ActionItem
import com.vision.kiosk.model.BatteryPowerSnapshot
import com.vision.kiosk.model.BatteryPowerState
import com.vision.kiosk.model.ConnectedPcInfo
import com.vision.kiosk.model.MediaDisplaySnapshot
import com.vision.kiosk.model.NotificationItem
import com.vision.kiosk.model.HostMetrics
import com.vision.kiosk.model.HomelabState
import com.vision.kiosk.model.PcPresence
import com.vision.kiosk.model.ScreenMode
import com.vision.kiosk.model.ServiceItem
import com.vision.kiosk.model.WeatherData
import com.vision.kiosk.model.WorkNotificationItem
import com.vision.kiosk.util.TabletWorkNotifications
import com.vision.kiosk.util.WorkHours
import com.vision.kiosk.ui.MetricGaugeMath
import com.vision.kiosk.ui.NotificationExpandState
import com.vision.kiosk.ui.ResponsiveMetrics
import com.vision.kiosk.ui.SideRailAccessibilityPolicy
import com.vision.kiosk.ui.SideRailGestureDetector
import com.vision.kiosk.ui.SystemUi
import com.vision.kiosk.model.VisionTheme
import com.vision.kiosk.ui.ActiveTheme
import com.vision.kiosk.ui.DayStripMath
import com.vision.kiosk.ui.controllers.MonitorController
import com.vision.kiosk.ui.MirrorScene
import com.vision.kiosk.ui.FaceArt
import com.vision.kiosk.ui.SectionRenderTracker
import com.vision.kiosk.ui.ServiceHealthDrawable
import com.vision.kiosk.ui.ThemeRes
import com.vision.kiosk.util.HomelabHeadline
import com.vision.kiosk.util.MonitorNavState
import com.vision.kiosk.ui.controllers.AiTabController
import com.vision.kiosk.ui.controllers.AppsTabController
import com.vision.kiosk.ui.controllers.MarketWidgetController
import com.vision.kiosk.ui.controllers.PcMediaTabController
import com.vision.kiosk.util.BatteryPowerMath
import com.vision.kiosk.util.BatteryPowerMonitor
import com.vision.kiosk.util.IdleEcoController
import com.vision.kiosk.util.NightModeHelper
import com.vision.kiosk.util.NightModeHelper.ManualOverride
import com.vision.kiosk.util.NotificationPriority
import com.vision.kiosk.util.ServiceHealth
import com.vision.kiosk.util.ServiceStatus
import com.vision.kiosk.util.TempLevel
import com.vision.kiosk.util.TempThresholds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Vision v2.1 Ana Kiosk Ekranı (Galaxy Tab A9 8/128 · Stock One UI).
 * 6 manuel sekme orkestrasyonu + MediaHostRuntime + Canlı USB Güç rozeti +
 * Boşta Eco Kehribar + Toplantıda/On Air + IME Inset uyumluluğu.
 */
class MainActivity : AppCompatActivity() {

    /** Monitör listesinde sunucu satırına dokununca eski ayrıntı görünümü açılır. */
    private var showServerDetail = false

    private val backCallback = object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() {
            if (isRailOpen) {
                closeRail(animate = true)
                return
            }
            if (currentMode == ScreenMode.APPS && appsController.handleBackPressed()) {
                return
            }
            if (currentMode == ScreenMode.AI && aiController.handleBackPressed()) {
                return
            }
            val nav = MonitorNavState.onBackPressed(
                isDashboardMode = currentMode == ScreenMode.DASHBOARD,
                showServerDetail = showServerDetail,
                hasPairedPcs = MediaHostRuntime.getMonitoredPcs().isNotEmpty()
            )
            if (nav.consumed) {
                showServerDetail = nav.showServerDetail
                renderDashboard()
                return
            }
            isEnabled = false
            try {
                onBackPressedDispatcher.onBackPressed()
            } finally {
                isEnabled = true
            }
        }
    }

    private val monitorController by lazy {
        val d = binding.dashboard
        MonitorController(
            d.monitorRows,
            d.monitorHint,
            onServerClick = {
                showServerDetail = true
                renderDashboard()
            },
            onUseMedia = { id, on ->
                prefs.selectedPcDeviceId = if (on) id else MediaSessionSelector.NONE
                MediaHostRuntime.selectPc(prefs.selectedPcDeviceId)
                pushPcMediaState()
                renderDashboard()
            },
            onRemoveRequest = { pc ->
                AlertDialog.Builder(this, ThemeRes.dialogThemeRes(this, isNightOrEcoVisual()))
                    .setTitle(getString(R.string.monitor_remove_title, pc.name))
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.monitor_remove) { _, _ ->
                        MediaHostRuntime.removePc(pc.deviceId)
                        renderDashboard()
                    }
                    .show()
            }
        )
    }

    private enum class NotifFilter { ALL, HOMELAB, WORK }

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: VisionPrefs
    private var appliedThemeKey: String = ""

    private val handler = Handler(Looper.getMainLooper())
    private val activityScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var runtimeScope: CoroutineScope? = null
    private var poller: HomelabPoller? = null
    private val api = HomelabApiClient()
    private lateinit var weatherClient: OpenMeteoClient
    private lateinit var batteryMonitor: BatteryPowerMonitor
    private lateinit var idleEcoController: IdleEcoController

    private var connected = false
    private var lastUnavailableReason: String? = null
    private var weatherData: WeatherData? = null
    private var weatherError: String? = null
    private var lastWeatherKey: String? = null
    private var lastMarketWatchlistJson: String = ""

    private var manualOverride = ManualOverride.NONE
    private var prevInWindow = false
    private var lastMinute = -1
    private var lastFormattedDayKey = ""
    private var cachedMmDateText = ""
    private var cachedInfoDateText = ""

    private var nightActive = false
    private var lastTouchMs = -60_000L
    private var imeVisible = false
    private var isRailOpen = true
    private var preRailFocusView: WeakReference<View>? = null
    private lateinit var edgeSwipeDetector: SideRailGestureDetector
    private val railInterpolator = DecelerateInterpolator()
    private val edgeHandlePillDrawable = GradientDrawable()
    private var currentMode = ScreenMode.MAGIC_MIRROR
    private var notifFilter = NotifFilter.ALL
    private var hasUnreadWorkNotif = false
    private var lastWorkNotifIds: Set<String> = emptySet()
    private var latestBattery: BatteryPowerSnapshot? = null

    private var mediaSnapshot: MediaDisplaySnapshot = MediaDisplaySnapshot()
    private var connectedPcs: List<ConnectedPcInfo> = emptyList()
    private var workNotifications: List<WorkNotificationItem> = emptyList()
    private var lastWorkTime = true
    private val dismissedWorkNotifIds = mutableSetOf<String>()
    private val notificationExpandState = NotificationExpandState()
    private var isRetryingConnection = false
    private val inFlightActionIds = mutableSetOf<String>()

    internal data class VisualStateSnapshot(
        val nightActive: Boolean,
        val ecoActive: Boolean,
        val themeKey: String
    )

    internal class VisualStateGuard {
        var lastAppliedBrightness: Float? = null
            private set

        var lastVisualState: VisualStateSnapshot? = null
            private set

        fun shouldApplyBrightness(targetBrightness: Float, force: Boolean = false): Boolean {
            if (!force && lastAppliedBrightness == targetBrightness) return false
            lastAppliedBrightness = targetBrightness
            return true
        }

        fun shouldApplyVisualState(snapshot: VisualStateSnapshot, force: Boolean = false): Boolean {
            if (!force && lastVisualState == snapshot) return false
            lastVisualState = snapshot
            return true
        }

        fun shouldTriggerOnNightModeEvaluated(prevNightActive: Boolean, nextNightActive: Boolean): Boolean =
            prevNightActive != nextNightActive || lastVisualState == null

        companion object {
            fun computeScreenBrightness(
                nightActive: Boolean,
                ecoActive: Boolean,
                currentMode: ScreenMode,
                appsNightDimBypassed: Boolean
            ): Float {
                val bypassForWebVideo = nightActive && currentMode == ScreenMode.APPS && appsNightDimBypassed
                return when {
                    nightActive && !bypassForWebVideo -> NightModeHelper.NIGHT_BRIGHTNESS
                    !nightActive && ecoActive -> NightModeHelper.ECO_BRIGHTNESS
                    else -> WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                }
            }
        }
    }

    private lateinit var aiController: AiTabController
    private val recordAudioPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (::aiController.isInitialized) aiController.onAudioPermissionResult(granted)
    }
    private lateinit var pcMediaController: PcMediaTabController
    private lateinit var appsController: AppsTabController
    private lateinit var marketController: MarketWidgetController
    private val renderTracker = SectionRenderTracker()
    private val visualStateGuard = VisualStateGuard()

    private val dateFormat = SimpleDateFormat("dd MMMM yyyy, EEEE", Locale("tr", "TR"))
    private val infoDateFormat = SimpleDateFormat("dd MMMM, EEEE", Locale("tr", "TR"))

    private val mediaHostListener = object : MediaHostRuntime.Listener {
        override fun onAgentsChanged() {
            if (::aiController.isInitialized) aiController.onAgentsChanged()
        }

        override fun onHostStatsChanged() {
            if (currentMode == ScreenMode.DASHBOARD) {
                renderDashboard()
            } else {
                renderTracker.markTabDirty(ScreenMode.DASHBOARD)
            }
        }

        override fun onMediaSnapshot(snapshot: MediaDisplaySnapshot) {
            handler.post {
                if (!isDestroyed && !isFinishing) {
                    mediaSnapshot = snapshot
                    pushPcMediaState()
                }
            }
        }

        override fun onConnectedPcsChanged(pcs: List<ConnectedPcInfo>) {
            if (currentMode == ScreenMode.DASHBOARD) {
                renderDashboard()
            } else {
                renderTracker.markTabDirty(ScreenMode.DASHBOARD)
            }
            handler.post {
                if (!isDestroyed && !isFinishing) {
                    connectedPcs = pcs
                    updateOnAirBadge()
                    pushPcMediaState()
                }
            }
        }

        override fun onWorkNotificationsChanged(items: List<WorkNotificationItem>) {
            handler.post {
                if (!isDestroyed && !isFinishing) {
                    handleWorkNotificationsUpdate(items + TabletWorkNotifications.items())
                }
            }
        }

        override fun onPresenceChanged(deviceId: String, presence: PcPresence) {
            handler.post {
                if (!isDestroyed && !isFinishing) {
                    connectedPcs = MediaHostRuntime.getConnectedPcs()
                    updateOnAirBadge()
                    pushPcMediaState()
                }
            }
        }

        override fun onServerError(message: String) {
            handler.post {
                if (!isDestroyed && !isFinishing) {
                    pushPcMediaState()
                }
            }
        }

        override fun onLocalIpChanged(ip: String?) {
            handler.post {
                if (!isDestroyed && !isFinishing) {
                    pcMediaController.refreshPairingInfo()
                }
            }
        }
    }

    // --------------------------------------------------------------- lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        prefs = VisionPrefs.get(this)
        // Başka bir ayar yazılmadan önce: taze kurulum mu?
        prefs.needsSetup()
        val theme = ActiveTheme.of(prefs)
        setTheme(theme.styleRes)
        appliedThemeKey = theme.key
        super.onCreate(savedInstanceState)
        // Stil değişince ekran yeniden kurulur; elle açılan/kapatılan gece korunur.
        savedInstanceState?.getString(STATE_NIGHT_OVERRIDE)?.let {
            manualOverride = ManualOverride.valueOf(it)
            prevInWindow = savedInstanceState.getBoolean(STATE_IN_WINDOW)
        }
        SystemUi.applyOrientation(this, prefs.isFlipped180)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        // Android 14 edge-to-edge IME klavye boşluğu
        SystemUi.applyImePadding(binding.contentFrame) { visible ->
            imeVisible = visible
            if (visible && idleEcoController.recordInteraction(SystemClock.elapsedRealtime())) {
                applyVisualState()
            }
        }

        weatherClient = OpenMeteoClient(HomelabApiClient.defaultClient(), PrefsWeatherCache(prefs))
        batteryMonitor = BatteryPowerMonitor(this) { snap ->
            latestBattery = snap
            renderBatteryBadge()
        }
        idleEcoController = IdleEcoController(prefs.idleEcoTimeoutMin, SystemClock.elapsedRealtime())
        edgeSwipeDetector = SideRailGestureDetector.create(
            density = resources.displayMetrics.density,
            touchSlopPx = ViewConfiguration.get(this).scaledTouchSlop.toFloat()
        )
        lastMarketWatchlistJson = prefs.marketWatchlistJson

        initControllers()
        onBackPressedDispatcher.addCallback(this, backCallback)
        setupTopBar()
        setupInfoPanel()
        setupDashboard()
        setupGauges()
        applyResponsiveSizes()
        ThemeRes.applyMonospaceIfNeeded(this, binding.root)
        applyMode(prefs.lastScreenMode, save = false, animate = false)
        renderAll()
        renderWeather()
        evaluateNightMode()
    }

    private fun initControllers() {
        aiController = AiTabController(
            context = this,
            rootView = binding.aiPanel.root,
            prefs = prefs,
            onRequestAudioPermission = {
                recordAudioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        )
        pcMediaController = PcMediaTabController(
            root = binding.pcMediaPanel.root,
            prefs = prefs,
            lifecycleScope = activityScope,
            getPairingPin = { MediaHostRuntime.getPairingPin() },
            onGenerateNewPin = { MediaHostRuntime.generateNewPin() },
            getLocalIp = { MediaHostRuntime.getLocalIp() },
            onSendCommand = { cmd, targetDeviceId ->
                MediaHostRuntime.sendCommand(cmd, targetDeviceId)
            },
            onSelectPc = { deviceId ->
                MediaHostRuntime.selectPc(deviceId)
                pushPcMediaState()
            },
            getServerError = { MediaHostRuntime.getServerError() },
            onSelectSource = { source, targetDeviceId ->
                MediaHostRuntime.sendSelectSource(source, targetDeviceId)
            },
            onSeek = { posMs, targetDeviceId ->
                MediaHostRuntime.sendSeek(posMs, targetDeviceId)
            }
        )
        appsController = AppsTabController(
            root = binding.appsPanel.root,
            prefs = prefs
        ).apply {
            onNightDimBypassChanged = { applyScreenBrightness() }
        }
        marketController = MarketWidgetController(
            context = this,
            containerView = binding.infoPanel.marketWidgetContainer,
            prefs = prefs
        )
        aiController.applyTheme(ThemeRes)
        marketController.applyTheme(ThemeRes)
        appsController.applyTheme()
        pcMediaController.applyTheme()
    }

    override fun onStart() {
        super.onStart()
        SystemUi.applyImmersive(this)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        runtimeScope = scope
        val p = HomelabPoller(
            client = api,
            scope = scope,
            onState = { onHomelabState() },
            onUnavailable = { reason -> onHomelabUnavailable(reason) }
        )
        poller = p
        updatePollerRelaxedState()
        p.start(prefs.homelabBaseUrl, prefs.homelabApiKey, prefs.pollIntervalSec)

        MediaHostRuntime.attach(this, prefs, mediaHostListener)
        mediaSnapshot = MediaHostRuntime.getSnapshot()
        connectedPcs = MediaHostRuntime.getConnectedPcs()
        TabletWorkNotifications.onChanged = {
            handleWorkNotificationsUpdate(
                MediaHostRuntime.getAllWorkNotifications() + TabletWorkNotifications.items()
            )
        }
        // Ekran başka uygulamadayken gelenler de okunmadı noktasını yaksın.
        handleWorkNotificationsUpdate(
            MediaHostRuntime.getAllWorkNotifications() + TabletWorkNotifications.items()
        )
        updateOnAirBadge()
        pushPcMediaState()

        batteryMonitor.start()
        appsController.onStart()
        startClock()
        // Eski sürümün önbelleğinde gün doğumu / yağış yoksa bir kez yenile.
        refreshWeather(force = PrefsWeatherCache(prefs).load()?.sunriseMinutes == -1)
        marketController.refresh(force = false)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_NIGHT_OVERRIDE, manualOverride.name)
        outState.putBoolean(STATE_IN_WINDOW, prevInWindow)
    }

    private fun shownTheme(): VisionTheme = VisionTheme.fromKey(appliedThemeKey)

    /**
     * Gündüz/akşam ya da hava değişince yeni stile geçer. Kullanımı bölmemek
     * için son dokunuştan bir dakika sonrasını bekler.
     */
    private fun switchThemeIfDue() {
        if (ActiveTheme.of(prefs).key == appliedThemeKey) return
        val busy = imeVisible || nightActive || idleEcoController.isEcoActive ||
            currentMode == ScreenMode.AI || currentMode == ScreenMode.APPS ||
            appsController.isWebViewOpen() || aiController.isStreaming()
        if (busy || SystemClock.elapsedRealtime() - lastTouchMs < 60_000L) return
        recreate()
    }

    override fun onResume() {
        super.onResume()
        if (ActiveTheme.of(prefs).key != appliedThemeKey) {
            recreate()
            return
        }
        SystemUi.applyImmersive(this)
        SystemUi.applyOrientation(this, prefs.isFlipped180)
        applyResponsiveSizes()
        requestedMode?.let { applyMode(it, save = true, animate = false) }
        requestedMode = null
        openRail(animate = false)
        if (currentMode == ScreenMode.PC_MEDIA) showMediaToolsAndScheduleHide()

        idleEcoController.setTimeoutMinutes(prefs.idleEcoTimeoutMin)
        if (idleEcoController.recordInteraction(SystemClock.elapsedRealtime())) {
            applyVisualState()
        }

        poller?.setTarget(prefs.homelabBaseUrl, prefs.homelabApiKey)
        poller?.setPollInterval(prefs.pollIntervalSec)
        updatePollerRelaxedState()
        if (weatherKey() != lastWeatherKey) refreshWeather(force = true)

        aiController.onProfilesChanged()
        aiController.onHermesUrlChanged()
        appsController.onResume(
            host = prefs.lowLevelHost,
            customJson = prefs.customAppShortcutsJson,
            connected = connected,
            state = if (connected) poller?.lastState() else null
        )
        // Ayarlardan dönüşte görünüm tercihleri değişmiş olabilir: her bölüm yeniden çizilir.
        renderTracker.invalidateAllSnapshots()
        renderTracker.markAllTabsDirty()
        if (prefs.marketWatchlistJson != lastMarketWatchlistJson) {
            lastMarketWatchlistJson = prefs.marketWatchlistJson
            marketController.refresh(force = true)
        }

        MediaHostRuntime.restartIfPortChanged(prefs)
        MediaHostRuntime.refreshLocalIp()
        evaluateNightMode()
        // Kayıtlı medya PC seçimi yeniden açılışta da geçerli olsun.
        prefs.selectedPcDeviceId.ifBlank { null }?.let { MediaHostRuntime.selectPc(it) }
        renderAll()
        updateOnAirBadge()
        pushPcMediaState()
        when (currentMode) {
            ScreenMode.PC_MEDIA -> pcMediaController.onTabShown()
            ScreenMode.AI -> aiController.onTabShown()
            else -> Unit
        }
        renderBatteryBadge()
        // Kurulum bitene kadar, ana ekrana her dönüşte açılır.
        if (prefs.needsSetup()) startActivity(Intent(this, SetupActivity::class.java))
    }

    override fun onStop() {
        super.onStop()
        appsController.onStop()
        aiController.onTabHidden()
        pcMediaController.onTabHidden()
        batteryMonitor.stop()
        MediaHostRuntime.detach(mediaHostListener)
        TabletWorkNotifications.onChanged = null
        poller?.stop()
        poller = null
        runtimeScope?.cancel()
        runtimeScope = null
        handler.removeCallbacks(clockRunnable)
        handler.removeCallbacks(feedbackRunnable)
        handler.removeCallbacks(notifFeedbackRunnable)
        handler.removeCallbacks(hideTopBarRunnable)
        handler.removeCallbacks(hideMediaToolsRunnable)
        binding.topBar.animate().cancel()
        binding.railScrim.animate().cancel()
        binding.railEdgeHandle.animate().cancel()
    }

    override fun onDestroy() {
        handler.removeCallbacks(clockRunnable)
        handler.removeCallbacks(feedbackRunnable)
        handler.removeCallbacks(notifFeedbackRunnable)
        handler.removeCallbacks(hideTopBarRunnable)
        handler.removeCallbacks(hideMediaToolsRunnable)
        batteryMonitor.stop()
        MediaHostRuntime.detach(mediaHostListener)
        aiController.release()
        pcMediaController.release()
        appsController.release()
        marketController.release()
        runtimeScope?.cancel()
        activityScope.cancel()
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) SystemUi.applyImmersive(this)
    }

    // ------------------------------------------------------------- responsive

    private fun screenDp(): Pair<Int, Int> {
        val dm = resources.displayMetrics
        val density = dm.density.coerceAtLeast(1f)
        return (dm.widthPixels / density).toInt() to (dm.heightPixels / density).toInt()
    }

    private fun applyResponsiveSizes() {
        val (wDp, hDp) = screenDp()
        val clockDp = ResponsiveMetrics.mirrorClockDp(wDp, hDp)
        val mm = binding.magicMirror
        mm.mmClockHour.setTextSize(TypedValue.COMPLEX_UNIT_DIP, clockDp)
        mm.mmClockColon.setTextSize(TypedValue.COMPLEX_UNIT_DIP, clockDp)
        mm.mmClockMinute.setTextSize(TypedValue.COMPLEX_UNIT_DIP, clockDp)
        MirrorScene.layoutClock(mm, shownTheme(), clockDp)

        val offlineLp = binding.dashboard.dashboardOfflineCard.layoutParams
        val targetW = (ResponsiveMetrics.centeredCardWidthDp(wDp, 540) * resources.displayMetrics.density).toInt()
        if (offlineLp.width != targetW && targetW > 0) {
            offlineLp.width = targetW
            binding.dashboard.dashboardOfflineCard.layoutParams = offlineLp
        }
    }

    // ------------------------------------------------------------------ üst bar

    private val hideTopBarRunnable = Runnable { closeRail(animate = true) }

    private val hideMediaToolsRunnable = Runnable {
        if (::pcMediaController.isInitialized) pcMediaController.setToolsVisible(false)
    }

    private fun railWidthPx(): Float = RAIL_WIDTH_DP * resources.displayMetrics.density

    private fun edgeHandleTargetAlpha(): Float =
        if (isNightOrEcoVisual()) EDGE_HANDLE_ALPHA_NIGHT else EDGE_HANDLE_ALPHA_DAY

    private fun scheduleRailAutoHide() {
        handler.removeCallbacks(hideTopBarRunnable)
        val accessibilityManager = getSystemService(AccessibilityManager::class.java)
        val touchExplorationEnabled = accessibilityManager?.isTouchExplorationEnabled == true
        val recommendedTimeoutMs = if (
            !touchExplorationEnabled &&
            accessibilityManager != null &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        ) {
            accessibilityManager.getRecommendedTimeoutMillis(
                TOP_BAR_AUTO_HIDE_MS.toInt(),
                AccessibilityManager.FLAG_CONTENT_ICONS or
                    AccessibilityManager.FLAG_CONTENT_TEXT or
                    AccessibilityManager.FLAG_CONTENT_CONTROLS
            ).toLong()
        } else {
            null
        }
        val delayMs = SideRailAccessibilityPolicy.resolveAutoHideDelayMs(
            baseTimeoutMs = TOP_BAR_AUTO_HIDE_MS,
            touchExplorationEnabled = touchExplorationEnabled,
            recommendedTimeoutMs = recommendedTimeoutMs
        )
        if (delayMs != null) {
            handler.postDelayed(hideTopBarRunnable, delayMs)
        }
    }

    private fun isInsideRailOverlay(view: View): Boolean {
        if (view === binding.railScrim) return true
        var current: Any? = view
        while (current is View) {
            if (current === binding.topBar) return true
            current = current.parent
        }
        return false
    }

    private fun showMediaToolsAndScheduleHide() {
        if (::pcMediaController.isInitialized) pcMediaController.setToolsVisible(true)
        handler.removeCallbacks(hideMediaToolsRunnable)
        handler.postDelayed(hideMediaToolsRunnable, TOP_BAR_AUTO_HIDE_MS)
    }

    private fun showTopBarAndScheduleHide() {
        openRail(animate = true)
    }

    private fun openRail(animate: Boolean) {
        val wasRailOpen = isRailOpen
        if (!wasRailOpen) {
            val focused = currentFocus
            preRailFocusView = if (focused != null && !isInsideRailOverlay(focused)) {
                WeakReference(focused)
            } else {
                null
            }
        }
        isRailOpen = true
        edgeSwipeDetector.reset()

        val content = binding.contentFrame
        val rail = binding.topBar
        val scrim = binding.railScrim
        val handle = binding.railEdgeHandle
        val state = SideRailAccessibilityPolicy.modalStateFor(isRailOpen = true)

        rail.animate().cancel()
        scrim.animate().cancel()
        handle.animate().cancel()

        content.importantForAccessibility = state.contentImportantForAccessibility
        content.descendantFocusability = state.contentDescendantFocusability

        rail.visibility = View.VISIBLE
        rail.descendantFocusability = state.railDescendantFocusability
        rail.isClickable = state.railInteractive
        rail.isFocusable = state.railInteractive
        rail.importantForAccessibility = state.railImportantForAccessibility
        ViewCompat.setAccessibilityPaneTitle(rail, getString(R.string.rail_pane_title))

        scrim.visibility = View.VISIBLE
        scrim.isClickable = state.scrimInteractive
        scrim.isFocusable = state.scrimInteractive
        scrim.importantForAccessibility = state.scrimImportantForAccessibility

        handle.isClickable = state.handleInteractive
        handle.isFocusable = state.handleInteractive
        handle.importantForAccessibility = state.handleImportantForAccessibility

        val activeTab = tabPillView(currentMode)
        if (!activeTab.requestFocus() && content.hasFocus()) {
            content.clearFocus()
        }
        activeTab.post {
            if (isRailOpen) {
                if (!activeTab.hasFocus()) activeTab.requestFocus()
                activeTab.sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_FOCUSED)
            }
        }

        if (animate) {
            rail.animate()
                .translationX(0f)
                .setDuration(RAIL_ANIM_MS)
                .setInterpolator(railInterpolator)
                .start()
            scrim.animate()
                .alpha(1f)
                .setDuration(RAIL_ANIM_MS)
                .setInterpolator(railInterpolator)
                .start()
            handle.animate()
                .alpha(0f)
                .setDuration(RAIL_ANIM_MS / 2)
                .withEndAction {
                    if (isRailOpen) handle.visibility = View.GONE
                }
                .start()
        } else {
            rail.translationX = 0f
            scrim.alpha = 1f
            handle.alpha = 0f
            handle.visibility = View.GONE
        }

        scheduleRailAutoHide()
    }

    private fun closeRail(animate: Boolean) {
        isRailOpen = false
        handler.removeCallbacks(hideTopBarRunnable)

        val content = binding.contentFrame
        val rail = binding.topBar
        val scrim = binding.railScrim
        val handle = binding.railEdgeHandle
        val closedX = -railWidthPx()
        val targetHandleAlpha = edgeHandleTargetAlpha()
        val state = SideRailAccessibilityPolicy.modalStateFor(isRailOpen = false)

        rail.animate().cancel()
        scrim.animate().cancel()
        handle.animate().cancel()

        content.importantForAccessibility = state.contentImportantForAccessibility
        content.descendantFocusability = state.contentDescendantFocusability

        ViewCompat.setAccessibilityPaneTitle(rail, null)
        rail.descendantFocusability = state.railDescendantFocusability
        rail.isClickable = state.railInteractive
        rail.isFocusable = state.railInteractive
        rail.importantForAccessibility = state.railImportantForAccessibility

        scrim.isClickable = state.scrimInteractive
        scrim.isFocusable = state.scrimInteractive
        scrim.importantForAccessibility = state.scrimImportantForAccessibility

        handle.visibility = View.VISIBLE
        handle.isClickable = state.handleInteractive
        handle.isFocusable = state.handleInteractive
        handle.importantForAccessibility = state.handleImportantForAccessibility

        val prevFocus = preRailFocusView?.get()
        preRailFocusView = null
        val restored = prevFocus != null &&
            SideRailAccessibilityPolicy.shouldRestorePreviousFocus(
                hasPreviousFocus = true,
                isAttachedToWindow = prevFocus.isAttachedToWindow,
                isShown = prevFocus.isShown
            ) &&
            prevFocus.requestFocus()
        val focusTarget = if (restored) prevFocus!! else handle
        if (!restored) {
            handle.requestFocus()
        }
        focusTarget.sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_FOCUSED)

        if (animate) {
            rail.animate()
                .translationX(closedX)
                .setDuration(RAIL_ANIM_MS)
                .setInterpolator(railInterpolator)
                .withEndAction {
                    if (!isRailOpen) rail.visibility = View.INVISIBLE
                }
                .start()
            scrim.animate()
                .alpha(0f)
                .setDuration(RAIL_ANIM_MS)
                .setInterpolator(railInterpolator)
                .withEndAction {
                    if (!isRailOpen) scrim.visibility = View.GONE
                }
                .start()
            handle.animate()
                .alpha(targetHandleAlpha)
                .setDuration(RAIL_ANIM_MS)
                .setInterpolator(railInterpolator)
                .start()
        } else {
            rail.translationX = closedX
            rail.visibility = View.INVISIBLE
            scrim.alpha = 0f
            scrim.visibility = View.GONE
            handle.alpha = targetHandleAlpha
        }
    }

    private fun isTouchInsideView(view: View, rawX: Float, rawY: Float): Boolean {
        if (view.visibility != View.VISIBLE) return false
        val loc = IntArray(2)
        view.getLocationOnScreen(loc)
        return rawX >= loc[0] && rawX <= loc[0] + view.width &&
            rawY >= loc[1] && rawY <= loc[1] + view.height
    }

    /** Dokunulan yerde yana sürüklenen bir şey (çubuk, kayan sıra, web sayfası) varsa sağa çekme ona kalır. */
    private fun hasSidewaysContent(view: View, rawX: Float, rawY: Float): Boolean {
        if (!isTouchInsideView(view, rawX, rawY)) return false
        if (view is AbsSeekBar || view is WebView) return true
        if (view.canScrollHorizontally(1) || view.canScrollHorizontally(-1)) return true
        if (view !is ViewGroup) return false
        return (0 until view.childCount).any { hasSidewaysContent(view.getChildAt(it), rawX, rawY) }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            lastTouchMs = SystemClock.elapsedRealtime()
            val exitedEco = idleEcoController.recordInteraction(lastTouchMs)
            if (exitedEco) {
                // Uyandıran dokunuş yutulur ama menüyü açan bir çekmenin başlangıcı olabilir.
                val swipeAllowed = !isRailOpen && !hasSidewaysContent(binding.root, ev.rawX, ev.rawY)
                if (!isRailOpen) edgeSwipeDetector.onTouchEvent(ev.actionMasked, ev.x, ev.y, false, swipeAllowed)
                applyVisualState()
                updatePollerRelaxedState()
                if (currentMode == ScreenMode.PC_MEDIA) showMediaToolsAndScheduleHide()
                return true
            }
        }

        if (isRailOpen) {
            if (ev.actionMasked == MotionEvent.ACTION_DOWN && ev.x <= railWidthPx()) {
                scheduleRailAutoHide()
            }
            return super.dispatchTouchEvent(ev)
        }

        val swipeAllowed = ev.actionMasked == MotionEvent.ACTION_DOWN &&
            !hasSidewaysContent(binding.root, ev.rawX, ev.rawY)
        when (edgeSwipeDetector.onTouchEvent(ev.actionMasked, ev.x, ev.y, false, swipeAllowed)) {
            SideRailGestureDetector.Result.CLAIM -> {
                val cancelEvent = MotionEvent.obtain(ev)
                cancelEvent.action = MotionEvent.ACTION_CANCEL
                super.dispatchTouchEvent(cancelEvent)
                cancelEvent.recycle()
                return true
            }
            SideRailGestureDetector.Result.TRIGGER_OPEN -> {
                val cancelEvent = MotionEvent.obtain(ev)
                cancelEvent.action = MotionEvent.ACTION_CANCEL
                super.dispatchTouchEvent(cancelEvent)
                cancelEvent.recycle()
                openRail(animate = true)
                return true
            }
            SideRailGestureDetector.Result.CONSUME -> return true
            SideRailGestureDetector.Result.PASS_THROUGH -> Unit
        }

        if (ev.actionMasked == MotionEvent.ACTION_DOWN &&
            currentMode == ScreenMode.PC_MEDIA &&
            !isTouchInsideView(binding.railEdgeHandle, ev.rawX, ev.rawY)
        ) {
            showMediaToolsAndScheduleHide()
        }

        return super.dispatchTouchEvent(ev)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        when (
            SideRailAccessibilityPolicy.classifyOpenRailKeyEvent(
                isRailOpen = isRailOpen,
                keyCode = event.keyCode,
                action = event.action,
                repeatCount = event.repeatCount
            )
        ) {
            SideRailAccessibilityPolicy.OpenRailKeyAction.CLOSE_RAIL -> {
                closeRail(animate = true)
                return true
            }
            SideRailAccessibilityPolicy.OpenRailKeyAction.CONSUME_ONLY -> {
                return true
            }
            SideRailAccessibilityPolicy.OpenRailKeyAction.REFRESH_AUTO_HIDE -> {
                scheduleRailAutoHide()
            }
            SideRailAccessibilityPolicy.OpenRailKeyAction.NONE -> Unit
        }
        return super.dispatchKeyEvent(event)
    }

    private fun setupTopBar() {
        binding.railEdgeHandle.setOnClickListener { openRail(animate = true) }
        binding.railScrim.setOnClickListener {
            if (isRailOpen) {
                closeRail(animate = true)
            }
        }
        binding.railScrim.setOnTouchListener { v, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN && isRailOpen) {
                v.performClick()
            }
            true
        }
        binding.btnModeMagicMirror.setOnClickListener { applyMode(ScreenMode.MAGIC_MIRROR, save = true) }
        binding.btnModeInfoPanel.setOnClickListener { applyMode(ScreenMode.INFO_PANEL, save = true) }
        binding.btnModeDashboard.setOnClickListener {
            val nextDetail = MonitorNavState.onDashboardTabTapped(
                alreadyInDashboard = currentMode == ScreenMode.DASHBOARD,
                showServerDetail = showServerDetail
            )
            if (nextDetail != showServerDetail) {
                showServerDetail = nextDetail
                renderDashboard()
            }
            applyMode(ScreenMode.DASHBOARD, save = true)
        }
        binding.btnModeAi.setOnClickListener { applyMode(ScreenMode.AI, save = true) }
        binding.btnModePcMedia.setOnClickListener { applyMode(ScreenMode.PC_MEDIA, save = true) }
        binding.btnModeApps.setOnClickListener { applyMode(ScreenMode.APPS, save = true) }
        binding.btnSettings.setOnClickListener { openSettings() }
        binding.btnNightQuickToggle.setOnClickListener { toggleNightQuick() }
        binding.btnRotate180.setOnClickListener { toggleFlip180() }
        binding.badgeBatteryPower.setOnClickListener { showBatteryDetailDialog() }
        binding.badgeOnAir.setOnClickListener { applyMode(ScreenMode.PC_MEDIA, save = true) }
        renderRotateButton()
        binding.badgeConnection.setOnClickListener {
            if (prefs.homelabBaseUrl.isBlank() || !connected) openSettings()
        }
        ThemeRes.applyClipToOutline(
            binding.btnModeMagicMirror,
            binding.btnModeInfoPanel,
            binding.btnModeAi,
            binding.btnModePcMedia,
            binding.btnModeDashboard,
            binding.btnModeApps,
            binding.badgeOnAir,
            binding.badgeConnection,
            binding.badgeBatteryPower
        )
    }

    private fun toggleFlip180() {
        prefs.isFlipped180 = !prefs.isFlipped180
        SystemUi.applyOrientation(this, prefs.isFlipped180)
        renderRotateButton()
        showTopBarAndScheduleHide()
    }

    private fun renderRotateButton() {
        val flipped = prefs.isFlipped180
        val nightVisual = isNightOrEcoVisual()
        val color = if (nightVisual) {
            ContextCompat.getColor(
                this,
                if (flipped) R.color.night_amber_primary else R.color.night_amber_secondary
            )
        } else {
            ThemeRes.color(this, if (flipped) R.attr.visionAccent else R.attr.visionTextSecondary)
        }
        binding.btnRotate180.imageTintList = ColorStateList.valueOf(color)
    }

    private fun openSettings() {
        startActivity(
            Intent(this, SettingsActivity::class.java).putExtra(EXTRA_NIGHT_ACTIVE, nightActive)
        )
    }

    private fun tabView(mode: ScreenMode): View = when (mode) {
        ScreenMode.MAGIC_MIRROR -> binding.magicMirror.root
        ScreenMode.INFO_PANEL -> binding.infoPanel.root
        ScreenMode.DASHBOARD -> binding.dashboard.root
        ScreenMode.AI -> binding.aiPanel.root
        ScreenMode.PC_MEDIA -> binding.pcMediaPanel.root
        ScreenMode.APPS -> binding.appsPanel.root
    }

    private fun tabPillView(mode: ScreenMode): View = when (mode) {
        ScreenMode.MAGIC_MIRROR -> binding.btnModeMagicMirror
        ScreenMode.INFO_PANEL -> binding.btnModeInfoPanel
        ScreenMode.DASHBOARD -> binding.btnModeDashboard
        ScreenMode.AI -> binding.btnModeAi
        ScreenMode.PC_MEDIA -> binding.btnModePcMedia
        ScreenMode.APPS -> binding.btnModeApps
    }

    private fun applyMode(mode: ScreenMode, save: Boolean, animate: Boolean = true) {
        if (mode != ScreenMode.DASHBOARD) showServerDetail = false
        val prevMode = currentMode
        if (save) prefs.lastScreenMode = mode

        if (prevMode != mode) {
            when (prevMode) {
                ScreenMode.AI -> aiController.onTabHidden()
                ScreenMode.PC_MEDIA -> pcMediaController.onTabHidden()
                ScreenMode.APPS -> appsController.onTabHidden()
                else -> Unit
            }
        }

        currentMode = mode
        if (mode == ScreenMode.INFO_PANEL) {
            hasUnreadWorkNotif = false
            updateInfoUnreadDot()
        }

        for (m in ScreenMode.entries) {
            val v = tabView(m)
            v.animate().cancel()
            if (m == mode) {
                v.visibility = View.VISIBLE
                if (animate && prevMode != mode) {
                    applyTabEntranceAnimation(v)
                } else {
                    v.alpha = 1f
                    v.scaleX = 1f
                    v.scaleY = 1f
                }
            } else {
                v.visibility = View.GONE
                v.alpha = 1f
                v.scaleX = 1f
                v.scaleY = 1f
            }
        }

        renderAllTabPills()
        scrollToActiveTabPill(mode)
        updatePollerRelaxedState()

        when (mode) {
            ScreenMode.AI -> aiController.onTabShown()
            ScreenMode.PC_MEDIA -> {
                MediaHostRuntime.refreshLocalIp()
                pushPcMediaState()
                pcMediaController.onTabShown()
                showMediaToolsAndScheduleHide()
            }
            ScreenMode.APPS -> appsController.onTabShown()
            ScreenMode.INFO_PANEL -> marketController.refresh(force = false)
            else -> Unit
        }
        applyVisualState()
        if (renderTracker.onTabSelected(mode)) {
            renderVisibleTab(mode)
        }
        if (mode == ScreenMode.MAGIC_MIRROR && animate) binding.magicMirror.mmDayStrip.playReveal()
    }

    private fun scrollToActiveTabPill(mode: ScreenMode) {
        val pill = tabPillView(mode)
        binding.topTabsScroll.post {
            val targetY = (pill.top - (binding.topTabsScroll.height - pill.height) / 2).coerceAtLeast(0)
            binding.topTabsScroll.smoothScrollTo(0, targetY)
        }
    }

    private fun renderAllTabPills() {
        val nightVisual = isNightOrEcoVisual()
        stylePill(binding.btnModeMagicMirror, binding.iconModeMagicMirror, binding.labelModeMagicMirror, currentMode == ScreenMode.MAGIC_MIRROR, nightVisual)
        stylePill(binding.btnModeInfoPanel, binding.iconModeInfoPanel, binding.labelModeInfoPanel, currentMode == ScreenMode.INFO_PANEL, nightVisual)
        stylePill(binding.btnModeDashboard, binding.iconModeDashboard, binding.labelModeDashboard, currentMode == ScreenMode.DASHBOARD, nightVisual)
        stylePill(binding.btnModeAi, binding.iconModeAi, binding.labelModeAi, currentMode == ScreenMode.AI, nightVisual)
        stylePill(binding.btnModePcMedia, binding.iconModePcMedia, binding.labelModePcMedia, currentMode == ScreenMode.PC_MEDIA, nightVisual)
        stylePill(binding.btnModeApps, binding.iconModeApps, binding.labelModeApps, currentMode == ScreenMode.APPS, nightVisual)
    }

    private fun applyTabEntranceAnimation(view: View) {
        view.alpha = 0.4f
        view.scaleX = 1f
        view.scaleY = 1f
        view.animate().alpha(1f).setDuration(140L).start()
    }

    private val tabAccessibilityDelegate = object : AccessibilityDelegateCompat() {
        override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfoCompat) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            info.roleDescription = getString(R.string.a11y_role_tab)
            info.isSelected = host.isSelected
        }
    }

    private fun stylePill(pill: View, icon: ImageView, label: TextView, active: Boolean, nightVisual: Boolean) {
        pill.isSelected = active
        ViewCompat.setAccessibilityDelegate(pill, tabAccessibilityDelegate)
        if (nightVisual) {
            val rootBlack = ContextCompat.getColor(this, R.color.night_root_black)
            pill.setBackgroundColor(rootBlack)
            val fg = ContextCompat.getColor(
                this,
                if (active) R.color.night_amber_primary else R.color.night_amber_muted
            )
            label.setTextColor(fg)
            icon.imageTintList = ColorStateList.valueOf(fg)
            return
        }
        pill.background =
            if (active) ThemeRes.drawable(this, R.attr.visionRailActiveDrawable) else null
        val fg = ThemeRes.color(
            this,
            if (active) R.attr.visionPillActiveTextColor else R.attr.visionTextSecondary
        )
        label.setTextColor(fg)
        icon.imageTintList = ColorStateList.valueOf(fg)
    }

    private fun updatePollerRelaxedState() {
        poller?.setBackgroundRelaxed(idleEcoController.isEcoActive || currentMode == ScreenMode.MAGIC_MIRROR)
    }

    private fun updateOnAirBadge() {
        val inMeeting = MediaHostRuntime.hasAnyMeeting()
        if (!inMeeting) {
            binding.badgeOnAir.visibility = View.GONE
            return
        }
        val app = MediaHostRuntime.getActiveMeetingApp()
        binding.badgeOnAirText.text = if (app.isNotBlank()) {
            getString(R.string.on_air_badge_fmt, app)
        } else {
            getString(R.string.on_air_badge)
        }
        val nightVisual = isNightOrEcoVisual()
        val dotColor = if (nightVisual) {
            ContextCompat.getColor(this, R.color.night_amber_primary)
        } else {
            ThemeRes.color(this, R.attr.visionDanger)
        }
        binding.badgeOnAirDot.backgroundTintList = ColorStateList.valueOf(dotColor)
        binding.badgeOnAirText.setTextColor(dotColor)
        if (nightVisual) {
            binding.badgeOnAir.setBackgroundColor(ContextCompat.getColor(this, R.color.night_root_black))
        } else {
            binding.badgeOnAir.background =
                ThemeRes.insetDrawable(this, R.attr.visionDangerButtonDrawable, verticalInsetDp = 5)
        }
        binding.badgeOnAir.visibility = View.VISIBLE
    }

    private fun handleWorkNotificationsUpdate(items: List<WorkNotificationItem>) {
        val newIds = items.map { it.id }.toSet()
        val hasNewArrived = newIds.any { it !in lastWorkNotifIds }
        lastWorkNotifIds = newIds
        workNotifications = items
        // Mesai dışında gelen, mesai açılınca okunmadı görünsün.
        if (hasNewArrived && (currentMode != ScreenMode.INFO_PANEL || !isWorkTime())) {
            hasUnreadWorkNotif = true
        }
        if (items.isEmpty()) {
            hasUnreadWorkNotif = false
        }
        updateInfoUnreadDot()
        if (currentMode == ScreenMode.INFO_PANEL) {
            renderNotifications()
        } else {
            renderTracker.markTabDirty(ScreenMode.INFO_PANEL)
        }
    }

    /** Mesai filtresi kapalıysa her zaman mesai sayılır. */
    private fun isWorkTime(): Boolean = !prefs.workHoursEnabled ||
        WorkHours.isOpen(Calendar.getInstance(), prefs.workStartMinutes, prefs.workEndMinutes)

    private fun visibleWorkNotifications(): List<WorkNotificationItem> =
        if (!isWorkTime()) emptyList()
        else TabletWorkNotifications.withoutPcCopies(workNotifications, TabletWorkNotifications.coveredApps(this))
            .filterNot { it.id in dismissedWorkNotifIds }

    private fun updateInfoUnreadDot() {
        val show = hasUnreadWorkNotif && visibleWorkNotifications().isNotEmpty()
        binding.dotInfoUnread.visibility = if (show) View.VISIBLE else View.GONE
        if (show) {
            val tint = if (isNightOrEcoVisual()) {
                ContextCompat.getColor(this, R.color.night_amber_primary)
            } else {
                ThemeRes.color(this, R.attr.visionAccent)
            }
            binding.dotInfoUnread.backgroundTintList = ColorStateList.valueOf(tint)
        }
    }

    // ------------------------------------------------------------- pil & güç

    private fun renderBatteryBadge() {
        val snap = latestBattery ?: return
        binding.badgeBatteryText.text = BatteryPowerMath.formatBadgeText(snap)
        val nightVisual = isNightOrEcoVisual()
        val dotColor: Int
        val textColor: Int
        if (nightVisual) {
            binding.badgeBatteryPower.setBackgroundColor(ContextCompat.getColor(this, R.color.night_root_black))
            dotColor = ContextCompat.getColor(this, R.color.night_amber_secondary)
            textColor = ContextCompat.getColor(this, R.color.night_amber_primary)
        } else {
            binding.badgeBatteryPower.background =
                ThemeRes.insetDrawable(this, R.attr.visionBadgeNeutralDrawable, verticalInsetDp = 5)
            dotColor = when (snap.state) {
                BatteryPowerState.CHARGING -> ThemeRes.color(this, R.attr.visionSuccess)
                BatteryPowerState.CAP_STABLE -> ThemeRes.color(this, R.attr.visionAccent)
                BatteryPowerState.DRAINING -> ThemeRes.color(this, R.attr.visionDanger)
                BatteryPowerState.WARM -> ThemeRes.color(this, R.attr.visionWarning)
                BatteryPowerState.ON_BATTERY -> ThemeRes.color(this, R.attr.visionTextMuted)
            }
            textColor = when (snap.state) {
                BatteryPowerState.DRAINING -> ThemeRes.color(this, R.attr.visionDanger)
                BatteryPowerState.WARM -> ThemeRes.color(this, R.attr.visionWarning)
                else -> ThemeRes.color(this, R.attr.visionTextSecondary)
            }
        }
        binding.badgeBatteryDot.backgroundTintList = ColorStateList.valueOf(dotColor)
        binding.badgeBatteryText.setTextColor(textColor)
    }

    private fun showBatteryDetailDialog() {
        val snap = latestBattery ?: return
        val message = buildString {
            appendLine("Durum: ${snap.statusLabel}")
            appendLine("Kaynak: ${snap.pluggedSource}  •  Seviye: %${snap.percent}")
            appendLine("Net Güç: ${BatteryPowerMath.formatSignedWatts(snap.netWatts)}")
            appendLine("Anlık Akım: ${String.format(Locale.US, "%.0f mA", snap.currentNowMa)}")
            appendLine("Ortalama Akım: ${String.format(Locale.US, "%.0f mA", snap.currentAvgMa)}")
            appendLine("Voltaj: ${snap.voltageMv} mV")
            append("Sıcaklık: ${String.format(Locale.US, "%.1f °C", snap.tempC)}")
            if (snap.isAtProtectionCap) {
                append("\n\nMaksimum pil koruması (%80) devrede — USB akımı denge konumunda.")
            } else if (snap.state == BatteryPowerState.DRAINING) {
                append("\n\nUyarı: Ekran/yük tüketimi giriş gücünü aşıyor. Daha güçlü USB portu veya Dengeli profil önerilir.")
            }
        }
        AlertDialog.Builder(this, ThemeRes.dialogThemeRes(this, isNightOrEcoVisual()))
            .setTitle(R.string.battery_detail_title)
            .setMessage(message)
            .setPositiveButton(R.string.battery_detail_close, null)
            .show()
    }

    // ------------------------------------------------------------- sparkline & gauge

    private fun setupGauges() {
        val d = binding.dashboard
        styleGauges(isNightOrEcoVisual())
        d.ramGauge.setThresholds(warnAt = -1f, dangerAt = 0.90f)
        d.diskGauge.setThresholds(warnAt = -1f, dangerAt = 0.90f)
        d.tempGauge.setThresholds(warnAt = 0.60f, dangerAt = 0.80f)
        d.servicesSummaryRow.setOnClickListener { showServicesDialog() }
    }

    private fun styleGauges(night: Boolean) {
        val d = binding.dashboard
        val track = ThemeRes.color(this, R.attr.visionBorderColor, night)
        val fill = ThemeRes.color(this, R.attr.visionTextPrimary, night)
        val warn = ThemeRes.color(this, R.attr.visionWarning, night)
        val danger = ThemeRes.color(this, R.attr.visionDanger, night)
        val mark = ThemeRes.color(this, R.attr.visionAccent, night)
        for (g in listOf(d.cpuGauge, d.ramGauge, d.diskGauge, d.tempGauge)) {
            g.setColors(track = track, fill = fill, warnColor = warn, dangerColor = danger, tickColor = mark)
        }
    }

    // ------------------------------------------------------------- saat, eco & gece

    private val clockRunnable = object : Runnable {
        override fun run() {
            val now = Calendar.getInstance()
            val hour = now.get(Calendar.HOUR_OF_DAY)
            val minute = now.get(Calendar.MINUTE)
            val second = now.get(Calendar.SECOND)
            val workTime = isWorkTime()
            if (workTime != lastWorkTime) {
                lastWorkTime = workTime
                updateInfoUnreadDot()
                renderNotifications()
            }
            val hh = "%02d".format(hour)
            val min = "%02d".format(minute)
            val ss = "%02d".format(second)

            val dayKey = "${now.get(Calendar.YEAR)}-${now.get(Calendar.DAY_OF_YEAR)}"
            if (dayKey != lastFormattedDayKey) {
                val dayRolledOver = lastFormattedDayKey.isNotEmpty()
                lastFormattedDayKey = dayKey
                cachedMmDateText = dateFormat.format(now.time)
                cachedInfoDateText = infoDateFormat.format(now.time)
                if (dayRolledOver) {
                    MirrorScene.apply(binding.magicMirror, shownTheme(), night = isNightOrEcoVisual())
                }
            }

            val mm = binding.magicMirror
            mm.mmClockHour.text = hh
            mm.mmClockMinute.text = min
            mm.mmSeconds.text = ss
            mm.mmDate.text = cachedMmDateText

            val info = binding.infoPanel
            info.infoClockHour.text = hh
            info.infoClockMinute.text = min
            info.infoSeconds.text = ss
            info.infoDate.text = cachedInfoDateText

            // Susan bir PC'nin satırı da güncellensin.
            if (currentMode == ScreenMode.DASHBOARD && now.get(Calendar.SECOND) % 5 == 0) renderDashboard()
            if (currentMode == ScreenMode.PC_MEDIA && mediaSnapshot.activeState == null) {
                pcMediaController.refreshPairingInfo()
            }

            if (hour * 60 + minute != lastMinute) {
                lastMinute = hour * 60 + minute
                pcMediaController.updateNightClock("$hh:$min")
                evaluateNightMode()
                applyClockDrift(hour, minute)
                renderDayStrip()
                // Hava yarım saatte bir tazelenir (istemci taze önbelleği yeniden indirmez).
                if (minute % 10 == 0) refreshWeather(force = false)
                switchThemeIfDue()
            }

            // Boşta Eco Kehribar değerlendirmesi (video / AI stream / klavye / gece iken baskılanır)
            val ecoSuppressed = appsController.isWebViewOpen() ||
                aiController.isStreaming() ||
                imeVisible ||
                nightActive
            if (idleEcoController.tick(SystemClock.elapsedRealtime(), ecoSuppressed)) {
                applyVisualState()
                updatePollerRelaxedState()
            }

            val nextTickMs = 1000L - (now.get(Calendar.MILLISECOND) % 1000L)
            handler.postDelayed(this, nextTickMs.coerceIn(100L, 1000L))
        }
    }

    private fun renderDayStrip() {
        if (currentMode == ScreenMode.MAGIC_MIRROR) {
            renderMagicMirrorDayStrip()
        } else {
            renderTracker.markTabDirty(ScreenMode.MAGIC_MIRROR)
        }
        if (currentMode == ScreenMode.INFO_PANEL) {
            renderInfoRainNote()
        } else {
            renderTracker.markTabDirty(ScreenMode.INFO_PANEL)
        }
    }

    private fun renderMagicMirrorDayStrip() {
        val todos = if (connected) poller?.lastState()?.todos.orEmpty() else emptyList()
        val tasks = todos.mapNotNull { todo ->
            DayStripMath.parseMinutes(todo.dueTime)?.let { DayStripMath.Task(it, todo.title, todo.done) }
        }
        val data = weatherData
        val rain = data?.rainByHour.orEmpty()
        val cal = Calendar.getInstance()
        val now = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        val dayKey = "${cal.get(Calendar.YEAR)}-${cal.get(Calendar.DAY_OF_YEAR)}"
        val city = data?.cityName ?: prefs.cityName
        val temperature = data?.let { "${it.temperatureC.roundToInt()}°" }.orEmpty()
        val sunrise = data?.sunriseMinutes ?: -1
        val sunset = data?.sunsetMinutes ?: -1
        val snapshot = SectionRenderTracker.DayStripSnapshot(
            dayKey = dayKey,
            minutes = now,
            city = city,
            temperature = temperature,
            sunriseMinutes = sunrise,
            sunsetMinutes = sunset,
            rainByHour = rain,
            tasks = tasks
        )
        if (!renderTracker.shouldRenderDayStrip(snapshot)) return
        binding.magicMirror.mmDayStrip.setData(now, sunrise, sunset, rain, tasks)
        binding.magicMirror.mmFace.data = FaceArt.Data(
            minutes = now,
            date = cal.time,
            city = city,
            temperature = temperature,
            sunrise = sunrise,
            sunset = sunset,
            tasks = tasks
        )
    }

    private fun renderInfoRainNote() {
        val rain = weatherData?.rainByHour.orEmpty()
        val now = nowMinutes()
        val rainHour = DayStripMath.nextRainHour(rain, now)
        if (!renderTracker.shouldRenderRainNote(SectionRenderTracker.RainNoteSnapshot(rainHour))) return
        val note = binding.infoPanel.infoRainNote
        note.visibility = if (rainHour == null) View.GONE else View.VISIBLE
        if (rainHour != null) note.text = getString(R.string.rain_note_fmt, rainHour)
    }

    private fun applyClockDrift(hour: Int, minute: Int) {
        val mmRow = binding.magicMirror.mmClockRow
        if (!isNightOrEcoVisual()) {
            mmRow.translationX = 0f
            mmRow.translationY = 0f
            return
        }
        val d = resources.displayMetrics.density
        val slot = (hour * 6 + minute / 10) % 4
        val (dx, dy) = when (slot) {
            1 -> 6f to -4f
            2 -> -6f to 4f
            3 -> 4f to 6f
            else -> 0f to 0f
        }
        mmRow.translationX = dx * d
        mmRow.translationY = dy * d
    }

    private fun startClock() {
        handler.removeCallbacks(clockRunnable)
        handler.post(clockRunnable)
    }

    private fun nowMinutes(): Int {
        val c = Calendar.getInstance()
        return c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE)
    }

    private fun evaluateNightMode() {
        val now = nowMinutes()
        var state = NightModeHelper.evaluate(
            prefs.nightModeScheduleEnabled,
            prefs.nightStartMinutes,
            prefs.nightEndMinutes,
            now,
            manualOverride
        )
        manualOverride = NightModeHelper.reconcileOverrideOnWindowTransition(
            prevInWindow, state.inScheduleWindow, manualOverride
        )
        prevInWindow = state.inScheduleWindow
        state = NightModeHelper.evaluate(
            prefs.nightModeScheduleEnabled,
            prefs.nightStartMinutes,
            prefs.nightEndMinutes,
            now,
            manualOverride
        )
        val prevNightActive = nightActive
        nightActive = state.isActive
        if (visualStateGuard.shouldTriggerOnNightModeEvaluated(prevNightActive, nightActive)) {
            applyVisualState()
        }
    }

    private fun toggleNightQuick() {
        val current = NightModeHelper.evaluate(
            prefs.nightModeScheduleEnabled,
            prefs.nightStartMinutes,
            prefs.nightEndMinutes,
            nowMinutes(),
            manualOverride
        )
        manualOverride = NightModeHelper.toggleManual(current)
        evaluateNightMode()
    }

    private fun isNightOrEcoVisual(): Boolean = nightActive || idleEcoController.isEcoActive

    private fun applyScreenBrightness(force: Boolean = false) {
        val targetBrightness = VisualStateGuard.computeScreenBrightness(
            nightActive = nightActive,
            ecoActive = idleEcoController.isEcoActive,
            currentMode = currentMode,
            appsNightDimBypassed = appsController.isNightDimBypassed()
        )
        if (!visualStateGuard.shouldApplyBrightness(targetBrightness, force)) return
        val lp = window.attributes
        lp.screenBrightness = targetBrightness
        window.attributes = lp
    }

    private fun applyVisualState(force: Boolean = false) {
        applyScreenBrightness(force)

        val snapshot = VisualStateSnapshot(
            nightActive = nightActive,
            ecoActive = idleEcoController.isEcoActive,
            themeKey = shownTheme().key
        )
        if (!visualStateGuard.shouldApplyVisualState(snapshot, force)) return

        val active = isNightOrEcoVisual()

        val rootBlack = ContextCompat.getColor(this, R.color.night_root_black)
        binding.root.setBackgroundColor(
            if (active) rootBlack else ThemeRes.color(this, R.attr.visionBackground)
        )
        binding.topBar.setBackgroundColor(
            if (active) rootBlack else ThemeRes.color(this, R.attr.visionTopBarBg)
        )
        binding.topBar.alpha = 1.0f
        binding.topBarDivider.setBackgroundColor(ThemeRes.color(this, R.attr.visionDividerColor, active))
        binding.btnSettings.imageTintList = ColorStateList.valueOf(
            ThemeRes.color(this, R.attr.visionTextPrimary, active)
        )

        val amberPrimary = ContextCompat.getColor(this, R.color.night_amber_primary)
        val amberSecondary = ContextCompat.getColor(this, R.color.night_amber_secondary)
        val amberMuted = ContextCompat.getColor(this, R.color.night_amber_muted)
        edgeHandlePillDrawable.cornerRadius = 2f * resources.displayMetrics.density
        edgeHandlePillDrawable.setColor(
            if (active) amberSecondary else ThemeRes.color(this, R.attr.visionTextMuted)
        )
        binding.railEdgeHandlePill.background = edgeHandlePillDrawable
        if (!isRailOpen) {
            binding.railEdgeHandle.alpha = edgeHandleTargetAlpha()
        }
        val toggleColor = if (nightActive) amberPrimary else if (active) amberSecondary else ThemeRes.color(this, R.attr.visionTextSecondary)
        binding.nightLabel.text = getString(if (nightActive) R.string.night_label_on else R.string.night_label)
        binding.nightLabel.setTextColor(toggleColor)
        binding.nightIcon.imageTintList = ColorStateList.valueOf(toggleColor)

        val textPrimary = ThemeRes.color(this, R.attr.visionTextPrimary)
        val textSecondary = ThemeRes.color(this, R.attr.visionTextSecondary)
        val textMuted = ThemeRes.color(this, R.attr.visionTextMuted)

        // Monitör listesi
        val dash = binding.dashboard
        dash.monitorTitle.setTextColor(if (active) amberPrimary else textPrimary)
        dash.monitorHint.setTextColor(if (active) amberSecondary else textSecondary)
        dash.monitorAddInfo.setTextColor(if (active) amberSecondary else textSecondary)
        dash.monitorAdd.setTextColor(if (active) amberSecondary else ThemeRes.color(this, R.attr.visionAccent))
        monitorController.night = active

        // Sekme 1 — MagicMirror
        val mm = binding.magicMirror
        if (active) {
            mm.mmClockHour.setTextColor(amberPrimary)
            mm.mmClockColon.setTextColor(amberPrimary)
            mm.mmClockMinute.setTextColor(amberPrimary)
            mm.mmSeconds.setTextColor(amberMuted)
            mm.mmLocationWeather.setTextColor(amberSecondary)
            mm.mmWeatherIcon.imageTintList = ColorStateList.valueOf(amberSecondary)
            mm.mmDate.setTextColor(amberSecondary)
        } else {
            mm.mmClockHour.setTextColor(textPrimary)
            mm.mmClockColon.setTextColor(textPrimary)
            mm.mmClockMinute.setTextColor(textPrimary)
            mm.mmSeconds.setTextColor(textMuted)
            mm.mmLocationWeather.setTextColor(textPrimary)
            mm.mmDate.setTextColor(textSecondary)
        }
        mm.mmDayStrip.setNight(active)
        MirrorScene.apply(mm, shownTheme(), night = active)
        binding.infoPanel.infoRainNote.alpha = 1.0f
        val mmAlpha = 1.0f
        mm.mmClockHour.alpha = mmAlpha
        mm.mmClockColon.alpha = mmAlpha
        mm.mmClockMinute.alpha = mmAlpha
        mm.mmSeconds.alpha = mmAlpha
        mm.mmLocationWeather.alpha = mmAlpha
        mm.mmWeatherIcon.alpha = mmAlpha
        mm.mmDate.alpha = mmAlpha

        // Sekme 2 — Bilgi Paneli
        val info = binding.infoPanel
        if (active) {
            info.infoClockHour.setTextColor(amberPrimary)
            info.infoClockColon.setTextColor(amberPrimary)
            info.infoClockMinute.setTextColor(amberPrimary)
            info.infoSeconds.setTextColor(amberMuted)
            info.infoDate.setTextColor(amberSecondary)
        } else {
            info.infoClockHour.setTextColor(textPrimary)
            info.infoClockColon.setTextColor(textPrimary)
            info.infoClockMinute.setTextColor(textPrimary)
            info.infoSeconds.setTextColor(textMuted)
            info.infoDate.setTextColor(textSecondary)
        }
        info.infoClockHour.alpha = mmAlpha
        info.infoClockColon.alpha = mmAlpha
        info.infoClockMinute.alpha = mmAlpha
        info.infoSeconds.alpha = mmAlpha
        info.infoDate.alpha = mmAlpha
        info.infoWeatherCard.alpha = 1.0f
        info.notificationsCard.alpha = 1.0f
        info.todoCard.alpha = 1.0f
        info.healthBar.alpha = 1.0f
        applyInfoPanelVisualState(active)
        marketController.applyNightMode(active)

        // Sekme 3 — Homelab
        binding.dashboard.btnDashBack.alpha = 1.0f
        binding.dashboard.dashboardOnlineContainer.alpha = 1.0f
        binding.dashboard.dashboardOfflineContainer.alpha = 1.0f
        applyDashboardVisualState(active)

        // Sekme 4, 5, 6
        aiController.applyNightMode(active)
        pcMediaController.applyNightMode(active)
        appsController.applyNightMode(nightActive)

        renderAllTabPills()
        renderBadge()
        renderBatteryBadge()
        updateOnAirBadge()
        updateInfoUnreadDot()
        renderRotateButton()

        val c = Calendar.getInstance()
        applyClockDrift(c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE))

        renderNotifFilterChips()
        val visualChanged = renderTracker.onVisualStateChanged(active, currentMode)
        if (visualChanged) {
            if (!active) {
                renderWeather()
            }
            renderVisibleTab(currentMode)
        }
    }

    private fun applyInfoPanelVisualState(night: Boolean) {
        val info = binding.infoPanel
        val primary = ThemeRes.color(this, R.attr.visionTextPrimary, night)
        val body = ThemeRes.color(this, R.attr.visionTextBody, night)
        val secondary = ThemeRes.color(this, R.attr.visionTextSecondary, night)
        val muted = ThemeRes.color(this, R.attr.visionTextMuted, night)
        val divider = ThemeRes.color(this, R.attr.visionDividerColor, night)
        val danger = ThemeRes.color(this, R.attr.visionDanger, night)
        val accent = ThemeRes.color(this, R.attr.visionAccent, night)

        // Hava durumu kartı
        info.infoWeatherCard.background = if (night) ContextCompat.getDrawable(this, R.drawable.bg_night_flat) else null
        info.btnWeatherRefresh.imageTintList = ColorStateList.valueOf(muted)
        info.infoWeatherTemp.setTextColor(primary)
        info.infoWeatherCity.setTextColor(secondary)
        info.infoWeatherDesc.setTextColor(body)
        info.infoWeatherRange.setTextColor(secondary)
        info.infoWeatherWind.setTextColor(muted)
        info.infoRainNote.setTextColor(secondary)

        // Ayırıcılar
        info.infoHeaderDivider.setBackgroundColor(divider)
        info.notifHeaderDivider.setBackgroundColor(divider)
        info.infoDivider1.setBackgroundColor(divider)
        info.todoHeaderDivider.setBackgroundColor(divider)
        info.infoDivider2.setBackgroundColor(divider)

        // Bildirimler kartı
        info.notificationsCard.background = if (night) ContextCompat.getDrawable(this, R.drawable.bg_night_flat) else null
        info.notificationsTitle.setTextColor(primary)
        info.notificationsCountBadge.background = ThemeRes.drawable(this, R.attr.visionBadgeNeutralDrawable, night)
        info.notificationsCountBadge.setTextColor(secondary)
        info.notificationsCriticalBadge.background = ThemeRes.drawable(this, R.attr.visionBadgeNeutralDrawable, night)
        info.notificationsCriticalBadge.setTextColor(danger)
        info.notificationsEmpty.setTextColor(muted)
        info.notifFeedbackBanner.background = ThemeRes.drawable(this, R.attr.visionBadgeNeutralDrawable, night)
        info.notifFeedbackBanner.setTextColor(accent)

        // Yapılacaklar kartı
        info.todoCard.background = if (night) ContextCompat.getDrawable(this, R.drawable.bg_night_flat) else null
        info.todoTitle.setTextColor(primary)
        info.todoCountBadge.background = ThemeRes.drawable(this, R.attr.visionBadgeNeutralDrawable, night)
        info.todoCountBadge.setTextColor(secondary)
        info.todoEmpty.setTextColor(muted)

        // Alt sağlık şeridi
        info.healthBar.background = if (night) {
            ContextCompat.getDrawable(this, R.drawable.bg_night_line)
        } else {
            ThemeRes.drawable(this, R.attr.visionCardDrawable)
        }
        info.healthCpu.setTextColor(primary)
        info.healthRam.setTextColor(secondary)
    }

    private fun applyDashboardVisualState(night: Boolean) {
        val d = binding.dashboard
        val primary = ThemeRes.color(this, R.attr.visionTextPrimary, night)
        val secondary = ThemeRes.color(this, R.attr.visionTextSecondary, night)
        val muted = ThemeRes.color(this, R.attr.visionTextMuted, night)

        // Çevrimdışı kart
        d.dashboardOfflineCard.background = if (night) {
            ContextCompat.getDrawable(this, R.drawable.bg_night_line)
        } else {
            ThemeRes.drawable(this, R.attr.visionCardDrawable)
        }
        val back = ColorStateList.valueOf(primary)
        for (i in 0 until d.btnDashBack.childCount) {
            when (val child = d.btnDashBack.getChildAt(i)) {
                is ImageView -> child.imageTintList = back
                is TextView -> child.setTextColor(primary)
            }
        }
        d.offlineIcon.imageTintList = ColorStateList.valueOf(muted)
        d.offlineTitle.setTextColor(primary)
        d.offlineDetail.setTextColor(secondary)

        // Çevrimiçi sunucu görünümü
        d.dashHeadline.setTextColor(primary)
        d.tvUptime.setTextColor(muted)
        d.diskLabel.setTextColor(muted)
        d.cpuLabel.setTextColor(muted)
        d.ramLabel.setTextColor(muted)
        d.tempLabel.setTextColor(muted)
        d.tvCpuValue.setTextColor(primary)
        d.cpuCaption.setTextColor(muted)
        d.ramPercentLabel.setTextColor(muted)
        d.servicesCount.setTextColor(primary)
        styleGauges(night)
    }

    // ------------------------------------------------------------- homelab veri

    private fun onHomelabState() {
        connected = true
        lastUnavailableReason = null
        appsController.onHomelabStateChanged(true, poller?.lastState())
        renderAll()
    }

    private fun onHomelabUnavailable(reason: String) {
        connected = false
        lastUnavailableReason = reason
        appsController.onHomelabStateChanged(false, null)
        renderAll()
    }

    private fun renderAll() {
        renderBadge()
        if (renderTracker.onDataUpdated(currentMode)) {
            renderVisibleTab(currentMode)
        }
    }

    private fun renderVisibleTab(mode: ScreenMode) {
        when (mode) {
            ScreenMode.MAGIC_MIRROR -> renderMagicMirrorDayStrip()
            ScreenMode.INFO_PANEL -> {
                renderInfoRainNote()
                renderHealth()
                renderNotifications()
                renderTodos()
            }
            ScreenMode.DASHBOARD -> renderDashboard()
            else -> Unit
        }
    }

    private fun renderBadge() {
        if (isNightOrEcoVisual()) {
            binding.badgeConnection.setBackgroundColor(ContextCompat.getColor(this, R.color.night_root_black))
            val amber = ContextCompat.getColor(this, R.color.night_amber_secondary)
            binding.badgeDot.backgroundTintList = ColorStateList.valueOf(amber)
            binding.badgeText.setTextColor(amber)
            binding.badgeText.text = when {
                connected -> getString(R.string.badge_connected)
                prefs.homelabBaseUrl.isBlank() -> getString(R.string.badge_no_url)
                else -> getString(R.string.badge_waiting)
            }
            return
        }
        val urlBlank = prefs.homelabBaseUrl.isBlank()
        when {
            connected -> {
                binding.badgeConnection.background =
                    ThemeRes.insetDrawable(this, R.attr.visionBadgeDrawable, verticalInsetDp = 5)
                binding.badgeDot.backgroundTintList =
                    ColorStateList.valueOf(ThemeRes.color(this, R.attr.visionSuccess))
                binding.badgeText.text = getString(R.string.badge_connected)
                binding.badgeText.setTextColor(ThemeRes.color(this, R.attr.visionTextPrimary))
            }
            urlBlank -> {
                binding.badgeConnection.background =
                    ThemeRes.insetDrawable(this, R.attr.visionBadgeNeutralDrawable, verticalInsetDp = 5)
                binding.badgeDot.backgroundTintList =
                    ColorStateList.valueOf(ThemeRes.color(this, R.attr.visionTextMuted))
                binding.badgeText.text = getString(R.string.badge_no_url)
                binding.badgeText.setTextColor(ThemeRes.color(this, R.attr.visionTextSecondary))
            }
            else -> {
                binding.badgeConnection.background =
                    ThemeRes.insetDrawable(this, R.attr.visionBadgeDrawable, verticalInsetDp = 5)
                binding.badgeDot.backgroundTintList =
                    ColorStateList.valueOf(ThemeRes.color(this, R.attr.visionWarning))
                binding.badgeText.text = getString(R.string.badge_waiting)
                binding.badgeText.setTextColor(ThemeRes.color(this, R.attr.visionTextPrimary))
            }
        }
    }

    private fun tempColor(tempC: Double): Int = ThemeRes.color(
        this,
        when (TempThresholds.level(tempC)) {
            TempLevel.NORMAL -> R.attr.visionSuccess
            TempLevel.HIGH -> R.attr.visionWarning
            TempLevel.CRITICAL -> R.attr.visionDanger
        },
        isNightOrEcoVisual()
    )

    private fun renderHealth() {
        val h = binding.infoPanel
        val night = isNightOrEcoVisual()
        val state = poller?.lastState()
        val host = if (connected) state?.host else null
        val services = if (host != null && state != null) state.services else emptyList()
        val running = services.count { ServiceStatus.classify(it.status) == ServiceHealth.RUNNING }
        val anyDown = services.any { ServiceStatus.classify(it.status) == ServiceHealth.DOWN }
        val snapshot = SectionRenderTracker.HealthSnapshot(
            connected = connected,
            host = host,
            runningServices = running,
            totalServices = services.size,
            anyServiceDown = anyDown
        )
        if (!renderTracker.shouldRenderHealth(snapshot)) return
        if (host != null && state != null) {
            h.healthBar.visibility = View.VISIBLE
            h.healthCpu.text = "CPU: ${"%.1f".format(Locale.US, host.cpuPercent)}%"
            h.healthRam.text = "RAM: ${"%.1f".format(Locale.US, host.ramUsedMb / 1024.0)} / " +
                "${"%.1f".format(Locale.US, host.ramTotalMb / 1024.0)} GB"
            h.healthTemp.text = "Sıcaklık: ${"%.1f".format(Locale.US, host.tempC)}°C"
            h.healthTemp.setTextColor(tempColor(host.tempC))
            h.healthServices.text = "Servisler: $running/${services.size} Aktif"
            h.healthServices.setTextColor(
                ThemeRes.color(
                    this,
                    when {
                        services.isNotEmpty() && running == services.size -> R.attr.visionSuccess
                        anyDown -> R.attr.visionDanger
                        else -> R.attr.visionWarning
                    },
                    night
                )
            )
        } else {
            h.healthBar.visibility = View.GONE
        }
    }

    // ------------------------------------------------------------ hava durumu

    private fun weatherKey(): String = "${prefs.cityName}|${prefs.latitude}|${prefs.longitude}"

    private fun refreshWeather(force: Boolean) {
        val scope = runtimeScope ?: return
        lastWeatherKey = weatherKey()
        val city = prefs.cityName
        val lat = prefs.latitude
        val lon = prefs.longitude
        scope.launch {
            when (val r = weatherClient.fetchWeather(city, lat, lon, forceRefresh = force)) {
                is WeatherResult.Success -> {
                    weatherData = r.data
                    weatherError = null
                }
                is WeatherResult.Offline -> weatherError = r.reason
                is WeatherResult.Error -> weatherError = r.message
            }
            renderWeather()
        }
    }

    private fun renderWeather() {
        val mm = binding.magicMirror
        val w = binding.infoPanel
        w.btnWeatherRefresh.alpha = 1.0f
        val nightVisual = isNightOrEcoVisual()
        val accentTint = if (nightVisual) {
            ContextCompat.getColor(this, R.color.night_amber_secondary)
        } else {
            ThemeRes.color(this, R.attr.visionAccent)
        }
        val mutedTint = if (nightVisual) {
            ContextCompat.getColor(this, R.color.night_amber_secondary)
        } else {
            ThemeRes.color(this, R.attr.visionTextMuted)
        }
        renderDayStrip()
        val data = weatherData
        if (data == null) {
            mm.mmWeatherIcon.setImageResource(R.drawable.ic_weather_cloudy)
            mm.mmWeatherIcon.imageTintList = ColorStateList.valueOf(mutedTint)
            mm.mmLocationWeather.text = prefs.cityName
            w.infoWeatherIcon.setImageResource(R.drawable.ic_weather_cloudy)
            w.infoWeatherIcon.imageTintList = ColorStateList.valueOf(mutedTint)
            w.infoWeatherTemp.text = "--°"
            w.infoWeatherCity.text = prefs.cityName
            w.infoWeatherDesc.text = weatherError ?: getString(R.string.weather_loading)
            w.infoWeatherRange.text = ""
            w.infoWeatherWind.text = ""
            return
        }
        val icon = iconFor(WmoCodeMapper.iconCategory(data.weatherCode))
        val temp = "${data.temperatureC.roundToInt()}°C"
        mm.mmWeatherIcon.setImageResource(icon)
        mm.mmWeatherIcon.imageTintList = ColorStateList.valueOf(accentTint)
        mm.mmLocationWeather.text = "${data.cityName} · $temp ${data.descriptionTr}"
        w.infoWeatherIcon.setImageResource(icon)
        w.infoWeatherIcon.imageTintList = ColorStateList.valueOf(accentTint)
        w.infoWeatherTemp.text = temp
        w.infoWeatherCity.text = data.cityName
        w.infoWeatherDesc.text = data.descriptionTr
        w.infoWeatherRange.text = "↓ ${data.minTempC.roundToInt()}°  ↑ ${data.maxTempC.roundToInt()}°"
        w.infoWeatherWind.text = "${data.windSpeedKmh.roundToInt()} km/s"
    }

    private fun iconFor(category: WeatherIconCategory): Int = when (category) {
        WeatherIconCategory.CLEAR -> R.drawable.ic_weather_clear
        WeatherIconCategory.PARTLY_CLOUDY -> R.drawable.ic_weather_partly_cloudy
        WeatherIconCategory.CLOUDY -> R.drawable.ic_weather_cloudy
        WeatherIconCategory.FOG -> R.drawable.ic_weather_fog
        WeatherIconCategory.DRIZZLE -> R.drawable.ic_weather_drizzle
        WeatherIconCategory.RAIN -> R.drawable.ic_weather_rain
        WeatherIconCategory.SNOW -> R.drawable.ic_weather_snow
        WeatherIconCategory.STORM -> R.drawable.ic_weather_storm
    }

    // --------------------------------------------------- Bilgi Paneli

    private fun setupInfoPanel() {
        val info = binding.infoPanel
        info.btnWeatherRefresh.setOnClickListener {
            info.btnWeatherRefresh.alpha = 0.35f
            refreshWeather(force = true)
        }
        info.healthBar.setOnClickListener { openSettings() }

        info.btnNotifFilterAll.setOnClickListener {
            notifFilter = NotifFilter.ALL
            renderNotifFilterChips()
            renderNotifications()
        }
        info.btnNotifFilterHomelab.setOnClickListener {
            notifFilter = NotifFilter.HOMELAB
            renderNotifFilterChips()
            renderNotifications()
        }
        info.btnNotifFilterWork.setOnClickListener {
            notifFilter = NotifFilter.WORK
            renderNotifFilterChips()
            renderNotifications()
        }
        ThemeRes.applyClipToOutline(
            info.btnNotifFilterAll,
            info.btnNotifFilterHomelab,
            info.btnNotifFilterWork,
            info.healthBar
        )
        renderNotifFilterChips()
    }

    private fun renderNotifFilterChips() {
        val n = binding.infoPanel
        styleFilterChip(n.btnNotifFilterAll, notifFilter == NotifFilter.ALL)
        styleFilterChip(n.btnNotifFilterHomelab, notifFilter == NotifFilter.HOMELAB)
        styleFilterChip(n.btnNotifFilterWork, notifFilter == NotifFilter.WORK)
    }

    private fun styleFilterChip(tv: TextView, active: Boolean) {
        val night = isNightOrEcoVisual()
        tv.background = ThemeRes.insetDrawable(
            this,
            if (active) R.attr.visionPillActiveDrawable else R.attr.visionPillInactiveDrawable,
            verticalInsetDp = 6,
            night = night
        )
        tv.setTextColor(
            ThemeRes.color(
                this,
                if (active) R.attr.visionPillActiveTextColor else R.attr.visionTextSecondary,
                night
            )
        )
    }

    private fun renderNotifications() {
        val n = binding.infoPanel
        val homelabItems: List<NotificationItem> = if (connected && notifFilter != NotifFilter.WORK) {
            poller?.lastState()?.notifications.orEmpty()
        } else {
            emptyList()
        }
        val workItems: List<WorkNotificationItem> = if (notifFilter != NotifFilter.HOMELAB) {
            visibleWorkNotifications()
        } else {
            emptyList()
        }

        val snapshot = SectionRenderTracker.NotificationsSnapshot(
            connected = connected,
            // Boş liste yazısı ve gövde gizleme de çizimi etkiler.
            filterKey = "${notifFilter.name}/${isWorkTime()}/${prefs.hideWorkNotificationText}",
            homelabItems = homelabItems,
            workItems = workItems
        )
        if (!renderTracker.shouldRenderNotifications(snapshot)) return

        n.notificationsList.removeAllViews()
        val totalCount = homelabItems.size + workItems.size
        n.notificationsCountBadge.text = "$totalCount"
        val critical = homelabItems.count {
            NotificationPriority.classify(it.priority) == NotificationPriority.PriorityLevel.CRITICAL
        }
        if (critical > 0) {
            n.notificationsCriticalBadge.visibility = View.VISIBLE
            n.notificationsCriticalBadge.text = getString(R.string.notif_critical_count_fmt, critical)
        } else {
            n.notificationsCriticalBadge.visibility = View.GONE
        }

        n.notificationsEmpty.visibility = if (totalCount == 0) View.VISIBLE else View.GONE
        n.notificationsEmpty.text = getString(
            when {
                notifFilter == NotifFilter.WORK ->
                    if (isWorkTime()) R.string.notif_work_empty else R.string.notif_work_off_hours
                connected || workItems.isNotEmpty() -> R.string.notifications_empty_none
                else -> R.string.notifications_empty_waiting
            }
        )

        val night = isNightOrEcoVisual()
        val primary = ThemeRes.color(this, R.attr.visionTextPrimary, night)
        val body = ThemeRes.color(this, R.attr.visionTextBody, night)
        val warning = ThemeRes.color(this, R.attr.visionWarning, night)
        val danger = ThemeRes.color(this, R.attr.visionDanger, night)
        val accent = ThemeRes.color(this, R.attr.visionAccent, night)
        val muted = ThemeRes.color(this, R.attr.visionTextMuted, night)

        // Teams, Outlook, sonra diğerleri; her uygulama kendi başlığında.
        val workGroups = workItems
            .groupBy { it.app to it.deviceName.takeIf { _ -> it.deviceId != TabletWorkNotifications.DEVICE_ID } }
            .toList()
            .sortedBy { (key, _) ->
                when (key.first) {
                    "Teams" -> 0
                    "Outlook" -> 1
                    else -> 2
                }
            }
        for ((key, items) in workGroups) {
            val (app, device) = key
            val icon = if (app.contains("Teams", ignoreCase = true)) R.drawable.ic_src_chat else R.drawable.ic_src_mail
            addRowGroup(n.notificationsList, listOfNotNull(app, device).joinToString(" · "), accent, icon)
            val hideBody = prefs.hideWorkNotificationText
            for (item in items) {
                val row = ItemNotificationBinding.inflate(layoutInflater, n.notificationsList, false)
                ThemeRes.applyMonospaceIfNeeded(this, row.root)
                row.notifTime.setTextColor(muted)
                row.notifTime.text = shortTime(item.timestamp)
                row.notifTitle.setTextColor(primary)
                row.notifBody.setTextColor(body)
                row.notifDismiss.setTextColor(muted)
                row.notifTitle.text = item.title
                val showBody = NotificationExpandState.shouldShowWorkBody(item.body, hideBody)
                if (showBody) {
                    row.notifBody.text = item.body
                }
                row.notifWorkAction.background = ThemeRes.insetDrawable(
                    this,
                    R.attr.visionButtonDrawable,
                    verticalInsetDp = 6,
                    night = night
                )
                row.notifWorkAction.setTextColor(accent)
                ThemeRes.applyClipToOutline(row.notifWorkAction)
                row.notifWorkAction.setText(
                    if (item.deviceId == TabletWorkNotifications.DEVICE_ID) {
                        R.string.notif_work_open_action
                    } else {
                        R.string.notif_work_focus_action
                    }
                )
                row.notifWorkAction.setOnClickListener { onWorkNotificationClicked(item) }
                val expandKey = NotificationExpandState.workKey(item)
                applyNotificationRowExpanded(
                    row = row,
                    expanded = notificationExpandState.isExpanded(expandKey),
                    showBody = showBody,
                    isWork = true
                )
                row.root.setOnClickListener {
                    val expanded = notificationExpandState.toggle(expandKey)
                    applyNotificationRowExpanded(
                        row = row,
                        expanded = expanded,
                        showBody = showBody,
                        isWork = true
                    )
                }
                row.notifDismiss.visibility = View.VISIBLE
                row.notifDismiss.setOnClickListener { dismissWorkNotification(item) }
                n.notificationsList.addView(row.root)
            }
        }

        if (homelabItems.isEmpty()) return
        val levels = homelabItems.map { NotificationPriority.classify(it.priority) }
        val headerColor = when {
            NotificationPriority.PriorityLevel.CRITICAL in levels -> danger
            NotificationPriority.PriorityLevel.HIGH in levels -> warning
            else -> accent
        }
        val homelab = getString(R.string.notif_filter_homelab)
        addRowGroup(n.notificationsList, homelab, headerColor, R.drawable.ic_src_server)
        for ((item, level) in homelabItems.zip(levels)) {
            val row = ItemNotificationBinding.inflate(layoutInflater, n.notificationsList, false)
            ThemeRes.applyMonospaceIfNeeded(this, row.root)
            row.notifTime.text = shortTime(item.timestamp)
            row.notifTime.setTextColor(
                when (level) {
                    NotificationPriority.PriorityLevel.CRITICAL -> danger
                    NotificationPriority.PriorityLevel.HIGH -> warning
                    NotificationPriority.PriorityLevel.NORMAL -> muted
                }
            )
            row.notifTitle.setTextColor(primary)
            row.notifTitle.text = item.title
            row.notifBody.setTextColor(body)
            val detail = listOfNotNull(
                item.source.takeIf { it.isNotBlank() && !it.equals(homelab, ignoreCase = true) },
                item.body.takeIf { it.isNotBlank() }
            ).joinToString(" · ")
            val showBody = detail.isNotEmpty()
            if (showBody) {
                row.notifBody.text = detail
            }
            val expandKey = NotificationExpandState.homelabKey(item)
            applyNotificationRowExpanded(
                row = row,
                expanded = notificationExpandState.isExpanded(expandKey),
                showBody = showBody,
                isWork = false
            )
            row.root.setOnClickListener {
                val expanded = notificationExpandState.toggle(expandKey)
                applyNotificationRowExpanded(
                    row = row,
                    expanded = expanded,
                    showBody = showBody,
                    isWork = false
                )
            }
            n.notificationsList.addView(row.root)
        }
    }

    private fun applyNotificationRowExpanded(
        row: ItemNotificationBinding,
        expanded: Boolean,
        showBody: Boolean,
        isWork: Boolean
    ) {
        val maxLines = NotificationExpandState.maxLinesFor(expanded)
        val ellipsize = if (expanded) null else TextUtils.TruncateAt.END
        row.notifTitle.maxLines = maxLines
        row.notifTitle.ellipsize = ellipsize
        if (showBody) {
            row.notifBody.visibility = View.VISIBLE
            row.notifBody.maxLines = maxLines
            row.notifBody.ellipsize = ellipsize
        } else {
            row.notifBody.visibility = View.GONE
        }
        row.notifWorkAction.visibility = if (isWork && expanded) View.VISIBLE else View.GONE
    }

    private fun addRowGroup(list: LinearLayout, label: String, color: Int, icon: Int? = null) {
        val group = ItemRowGroupBinding.inflate(layoutInflater, list, false)
        ThemeRes.applyMonospaceIfNeeded(this, group.root)
        group.groupLabel.text = label
        group.groupLabel.setTextColor(color)
        if (icon != null) {
            group.groupIcon.setImageResource(icon)
            group.groupIcon.imageTintList = ColorStateList.valueOf(color)
            group.groupIcon.visibility = View.VISIBLE
        }
        if (isNightOrEcoVisual()) {
            group.root.getChildAt(group.root.childCount - 1)
                .setBackgroundColor(ThemeRes.color(this, R.attr.visionBorderColor, true))
        }
        list.addView(group.root)
    }

    private fun dismissWorkNotification(item: WorkNotificationItem) {
        // PC bildirimi silinemez; yalnız bu ekrandan gizlenir.
        if (item.deviceId == TabletWorkNotifications.DEVICE_ID) {
            TabletWorkNotifications.dismiss(item.id)
        } else {
            dismissedWorkNotifIds.add(item.id)
        }
        updateInfoUnreadDot()
        renderNotifications()
    }

    private fun onWorkNotificationClicked(item: WorkNotificationItem) {
        val btnId = item.focusButtonId
        if (item.deviceId == TabletWorkNotifications.DEVICE_ID) {
            val launch = btnId?.let { packageManager.getLaunchIntentForPackage(it) }
            if (launch != null) startActivity(launch)
            return
        }
        if (btnId.isNullOrBlank()) {
            showNotifFeedback(getString(R.string.notif_work_focus_unavailable))
            return
        }
        val sent = MediaHostRuntime.sendDeckExec(item.deviceId, btnId)
        showNotifFeedback(
            if (sent) getString(R.string.notif_work_focus_sent, item.app)
            else getString(R.string.notif_work_focus_unavailable)
        )
    }

    private val notifFeedbackRunnable = Runnable {
        binding.infoPanel.notifFeedbackBanner.visibility = View.GONE
    }

    private fun showNotifFeedback(message: String) {
        val b = binding.infoPanel.notifFeedbackBanner
        b.text = message
        b.visibility = View.VISIBLE
        handler.removeCallbacks(notifFeedbackRunnable)
        handler.postDelayed(notifFeedbackRunnable, 4000L)
    }

    private fun shortTime(timestamp: String): String {
        val t = timestamp.indexOf('T')
        if (t >= 0 && timestamp.length >= t + 6) {
            val hm = timestamp.substring(t + 1, t + 6)
            if (hm[2] == ':' && hm.take(2).all { it.isDigit() } && hm.substring(3).all { it.isDigit() }) {
                return hm
            }
        }
        return timestamp
    }

    private fun renderTodos() {
        val t = binding.infoPanel
        val todos = if (connected) poller?.lastState()?.todos.orEmpty() else emptyList()
        val snapshot = SectionRenderTracker.TodosSnapshot(connected = connected, todos = todos)
        if (!renderTracker.shouldRenderTodos(snapshot)) return
        t.todoList.removeAllViews()
        val done = todos.count { it.done }
        t.todoCountBadge.text = "$done/${todos.size}"
        t.todoEmpty.visibility = if (todos.isEmpty()) View.VISIBLE else View.GONE
        t.todoEmpty.text = getString(
            if (connected) R.string.todo_empty_none else R.string.todo_empty_waiting
        )

        val night = isNightOrEcoVisual()
        val body = ThemeRes.color(this, R.attr.visionTextBody, night)
        val muted = ThemeRes.color(this, R.attr.visionTextMuted, night)
        val accent = ThemeRes.color(this, R.attr.visionAccent, night)
        val (timed, untimed) = todos.partition { !it.dueTime.isNullOrBlank() }
        for ((label, group) in listOf(R.string.todo_group_timed to timed, R.string.todo_group_untimed to untimed)) {
            if (group.isEmpty()) continue
            addRowGroup(t.todoList, getString(label), accent)
            for (item in group) {
                val row = ItemTodoBinding.inflate(layoutInflater, t.todoList, false)
                ThemeRes.applyMonospaceIfNeeded(this, row.root)
                row.todoCheck.setBoxColor(if (item.done) muted else accent)
                row.todoCheck.setFillColor(muted)
                row.todoCheck.checked = item.done
                row.todoTitle.text = item.title
                if (item.done) {
                    row.todoTitle.paintFlags = row.todoTitle.paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
                    row.todoTitle.setTextColor(muted)
                } else {
                    row.todoTitle.paintFlags =
                        row.todoTitle.paintFlags and Paint.STRIKE_THRU_TEXT_FLAG.inv()
                    row.todoTitle.setTextColor(body)
                }
                row.todoMeta.setTextColor(muted)
                row.todoMeta.text = item.dueTime?.takeIf { it.isNotBlank() } ?: item.category.orEmpty()
                t.todoList.addView(row.root)
            }
        }
    }

    // -------------------------------------------------------------- homelab

    private fun setupDashboard() {
        binding.dashboard.btnRetry.setOnClickListener {
            if (isRetryingConnection) return@setOnClickListener
            val scope = runtimeScope ?: return@setOnClickListener
            val activePoller = poller ?: return@setOnClickListener
            isRetryingConnection = true
            applyRetryButtonState()
            scope.launch {
                try {
                    activePoller.refreshNow()
                } finally {
                    isRetryingConnection = false
                    if (!isDestroyed && !isFinishing) {
                        applyRetryButtonState()
                    }
                }
            }
        }
        binding.dashboard.btnOpenSettings.setOnClickListener { openSettings() }
        binding.dashboard.monitorAdd.setOnClickListener {
            val info = binding.dashboard.monitorAddInfo
            info.tag = info.tag != true
            renderDashboard()
        }
        binding.dashboard.btnDashBack.setOnClickListener {
            val nextDetail = MonitorNavState.onBackButtonClicked(
                showServerDetail = showServerDetail,
                hasPairedPcs = MediaHostRuntime.getMonitoredPcs().isNotEmpty()
            )
            if (nextDetail != showServerDetail) {
                showServerDetail = nextDetail
                renderDashboard()
            }
        }
    }

    private fun renderDashboard() {
        val d = binding.dashboard
        val state = poller?.lastState()
        val host = if (connected) state?.host else null
        if (renderMonitor(host, state)) return
        if (host != null && state != null) {
            d.dashboardOnlineContainer.visibility = View.VISIBLE
            d.dashboardOfflineContainer.visibility = View.GONE

            val night = isNightOrEcoVisual()
            val tr = Locale("tr", "TR")
            val muted = ThemeRes.color(this, R.attr.visionTextMuted, night)
            val normal = ThemeRes.color(this, R.attr.visionTextPrimary, night)
            val danger = ThemeRes.color(this, R.attr.visionDanger, night)

            d.tvCpuValue.text = "%${host.cpuPercent.roundToInt()}"
            d.tvCpuValue.setTextColor(normal)
            d.cpuGauge.setFraction(MetricGaugeMath.fraction(host.cpuPercent, 0.0, 100.0))
            d.cpuCaption.text = getString(
                when {
                    host.cpuPercent >= 90 -> R.string.cpu_very_busy
                    host.cpuPercent >= 60 -> R.string.cpu_busy
                    else -> R.string.cpu_calm
                }
            )

            val ramPct = if (host.ramTotalMb > 0) host.ramUsedMb * 100.0 / host.ramTotalMb else 0.0
            d.tvRamValue.text = "%${ramPct.roundToInt()}"
            d.tvRamValue.setTextColor(if (ramPct >= 90) danger else normal)
            d.ramPercentLabel.text = String.format(
                tr, "%.1f / %.1f GB", host.ramUsedMb / 1024.0, host.ramTotalMb / 1024.0
            )
            d.ramGauge.setFraction(MetricGaugeMath.fraction(ramPct, 0.0, 100.0))

            d.tvTempValue.text = "${host.tempC.roundToInt()}°"
            val tempLevel = TempThresholds.level(host.tempC)
            d.tvTempValue.setTextColor(if (tempLevel == TempLevel.CRITICAL) danger else normal)
            d.tvTempBadge.text = getString(
                when (tempLevel) {
                    TempLevel.NORMAL -> R.string.temp_normal
                    TempLevel.HIGH -> R.string.temp_high
                    TempLevel.CRITICAL -> R.string.temp_critical
                }
            ).lowercase(tr)
            d.tvTempBadge.setTextColor(if (tempLevel == TempLevel.NORMAL) muted else tempColor(host.tempC))
            d.tempGauge.setFraction(MetricGaugeMath.fraction(host.tempC, 0.0, 100.0))

            val diskFull = host.diskUsedPercent >= 90
            d.tvDiskValue.text = "%${host.diskUsedPercent.roundToInt()}"
            d.tvDiskValue.setTextColor(if (diskFull) danger else normal)
            d.diskCaption.text = getString(
                when {
                    diskFull -> R.string.disk_critical
                    host.diskUsedPercent >= 80 -> R.string.disk_filling
                    else -> R.string.disk_ok
                }
            )
            d.diskCaption.setTextColor(if (diskFull) danger else muted)
            d.diskGauge.setFraction(MetricGaugeMath.fraction(host.diskUsedPercent, 0.0, 100.0))
            d.tvUptime.text = getString(R.string.uptime_fmt, formatUptime(host.uptimeHours))

            val down = state.services.filter { ServiceStatus.classify(it.status) == ServiceHealth.DOWN }
            val kind = HomelabHeadline.of(
                host.diskUsedPercent,
                TempThresholds.level(host.tempC) == TempLevel.CRITICAL,
                ramPct,
                down.size
            )
            d.dashHeadline.text = when (kind) {
                HomelabHeadline.Kind.DISK_FULL -> getString(R.string.headline_disk_full)
                HomelabHeadline.Kind.HOT -> getString(R.string.headline_hot)
                HomelabHeadline.Kind.RAM_FULL -> getString(R.string.headline_ram_full)
                HomelabHeadline.Kind.SERVICE_DOWN ->
                    if (down.size == 1) getString(R.string.headline_service_down_fmt, down[0].name)
                    else getString(R.string.headline_services_down_fmt, down.size)
                HomelabHeadline.Kind.OK -> getString(R.string.headline_ok)
            }
            val problem = kind != HomelabHeadline.Kind.OK
            d.dashHeadline.setCompoundDrawablesRelativeWithIntrinsicBounds(
                if (problem) R.drawable.ic_warning_line else 0, 0, 0, 0
            )
            d.dashHeadline.compoundDrawableTintList = ColorStateList.valueOf(danger)

            renderServices(state.services)
            renderActions(state.actions)
        } else {
            d.dashboardOnlineContainer.visibility = View.GONE
            d.dashboardOfflineContainer.visibility = View.VISIBLE
            val url = prefs.homelabBaseUrl.trim()
            d.offlineDetail.text = buildString {
                if (url.isBlank()) {
                    append(getString(R.string.dash_offline_no_url))
                    append("\n")
                    append(getString(R.string.dash_offline_set_url_hint))
                } else {
                    append(url)
                    lastUnavailableReason?.let { append("\n").append(it) }
                }
            }
            renderOfflineActions(url.isBlank())
        }
    }

    /**
     * Monitör listesini çizer ve true döner. Hiç PC yokken ve sunucu adresi girilmişken
     * (ya da sunucu ayrıntısı açıkken) false döner; o zaman sunucu görünümü çizilir.
     */
    private fun renderMonitor(host: HostMetrics?, state: HomelabState?): Boolean {
        val d = binding.dashboard
        val pcs = MediaHostRuntime.getMonitoredPcs()
        val hasServer = prefs.homelabBaseUrl.isNotBlank()
        val nav = MonitorNavState.visibility(
            hasPairedPcs = pcs.isNotEmpty(),
            hasServer = hasServer,
            showServerDetail = showServerDetail
        )
        d.dashboardMonitorContainer.visibility = if (nav.showList) View.VISIBLE else View.GONE
        d.dashboardDetailWrapper.visibility = if (nav.showList) View.GONE else View.VISIBLE
        d.btnDashBack.visibility = if (nav.showBackStrip) View.VISIBLE else View.GONE
        if (!nav.showList) return false
        d.dashboardOnlineContainer.visibility = View.GONE
        d.dashboardOfflineContainer.visibility = View.GONE

        val server = if (!hasServer) null else {
            val status = when {
                host == null -> getString(R.string.homelab_health_offline)
                else -> {
                    val services = state?.services.orEmpty()
                    val up = services.count { ServiceStatus.classify(it.status) != ServiceHealth.DOWN }
                    "$up/${services.size} servis · ayrıntı için dokun"
                }
            }
            MonitorController.Server(host, status)
        }
        monitorController.render(
            server,
            pcs,
            MonitorController.Use(
                connected = connectedPcs.map { it.deviceId }.toSet(),
                mediaId = MediaHostRuntime.getSelectedDeviceId()
            )
        )

        val address = MediaHostRuntime.getLocalIp()?.let { "$it:${prefs.mediaPort}" } ?: "tabletin IP adresi"
        val showInfo = pcs.isEmpty() || d.monitorAddInfo.tag == true
        d.monitorAddInfo.visibility = if (showInfo) View.VISIBLE else View.GONE
        if (showInfo) {
            d.monitorAddInfo.text = getString(R.string.monitor_add_info, address, MediaHostRuntime.getPairingPin())
        }
        d.monitorAdd.visibility = if (pcs.isEmpty()) View.GONE else View.VISIBLE
        return true
    }

    private fun renderOfflineActions(urlBlank: Boolean) {
        val d = binding.dashboard
        d.btnRetry.visibility = if (urlBlank) View.GONE else View.VISIBLE
        val settingsLp = d.btnOpenSettings.layoutParams as LinearLayout.LayoutParams
        settingsLp.marginStart = if (urlBlank) 0 else (10 * resources.displayMetrics.density).toInt()
        if (urlBlank) {
            stylePrimaryButton(d.btnOpenSettings)
        } else {
            stylePrimaryButton(d.btnRetry)
            styleSecondaryButton(d.btnOpenSettings)
        }
        setButtonIcon(d.btnOpenSettings, R.drawable.ic_settings)
        applyRetryButtonState(urlBlank)
    }

    private fun applyRetryButtonState(urlBlank: Boolean = prefs.homelabBaseUrl.trim().isBlank()) {
        val d = binding.dashboard
        val retrying = isRetryingConnection && !urlBlank
        d.btnRetry.isEnabled = !retrying
        d.btnRetry.isClickable = !retrying
        d.btnRetry.alpha = if (retrying) 0.6f else 1f
        d.btnRetry.setText(if (retrying) R.string.dash_retrying else R.string.dash_retry)
        d.retryProgress.visibility = if (retrying) View.VISIBLE else View.GONE
        val night = isNightOrEcoVisual()
        d.retryProgress.indeterminateTintList = ColorStateList.valueOf(
            ThemeRes.color(this, R.attr.visionAccent, night)
        )
    }

    private fun stylePrimaryButton(tv: TextView) {
        val night = isNightOrEcoVisual()
        tv.background = ThemeRes.drawable(this, R.attr.visionPrimaryButtonDrawable, night)
        tv.setTextColor(ThemeRes.color(this, R.attr.visionPrimaryButtonTextColor, night))
    }

    private fun styleSecondaryButton(tv: TextView) {
        val night = isNightOrEcoVisual()
        tv.background = ThemeRes.drawable(this, R.attr.visionButtonDrawable, night)
        tv.setTextColor(ThemeRes.color(this, R.attr.visionTextPrimary, night))
    }

    private fun setButtonIcon(tv: TextView, iconRes: Int) {
        val icon = ContextCompat.getDrawable(this, iconRes)
        tv.setCompoundDrawablesRelativeWithIntrinsicBounds(icon, null, null, null)
        tv.compoundDrawableTintList = ColorStateList.valueOf(tv.currentTextColor)
        tv.compoundDrawablePadding = (8 * resources.displayMetrics.density).toInt()
    }

    private fun formatUptime(hours: Int): String =
        if (hours >= 24) "${hours / 24} gün" else "$hours saat"

    private var shownServices: List<ServiceItem> = emptyList()

    private fun serviceColorAttr(health: ServiceHealth): Int = when (health) {
        ServiceHealth.RUNNING -> R.attr.visionTextMuted
        ServiceHealth.WARNING -> R.attr.visionWarning
        ServiceHealth.DOWN -> R.attr.visionDanger
    }

    private fun serviceStateLabel(health: ServiceHealth): String = getString(
        when (health) {
            ServiceHealth.RUNNING -> R.string.service_running
            ServiceHealth.WARNING -> R.string.service_warning
            ServiceHealth.DOWN -> R.string.service_down
        }
    )

    /** Her servis semantik şekille çizilir: çalışan dolu daire, uyarı üçgen, duran boş halka. */
    private fun renderServices(services: List<ServiceItem>) {
        shownServices = services
        if (!renderTracker.shouldRenderServices(SectionRenderTracker.ServicesSnapshot(services))) return
        val night = isNightOrEcoVisual()
        val d = binding.dashboard
        val dp = resources.displayMetrics.density
        d.servicesRows.removeAllViews()
        for (s in services) {
            val health = ServiceStatus.classify(s.status)
            val color = ThemeRes.color(this, serviceColorAttr(health), night)
            val dot = View(this).apply {
                background = ServiceHealthDrawable(health, color, 2f * dp)
                contentDescription = getString(R.string.a11y_service_status_fmt, s.name, serviceStateLabel(health))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            }
            val size = (12 * dp).toInt()
            d.servicesRows.addView(dot, LinearLayout.LayoutParams(size, size).apply { marginEnd = (8 * dp).toInt() })
        }
        val running = services.count { ServiceStatus.classify(it.status) == ServiceHealth.RUNNING }
        val down = services.filter { ServiceStatus.classify(it.status) != ServiceHealth.RUNNING }
        val summary = getString(R.string.services_summary_fmt, running, services.size)
        d.servicesCount.text =
            if (down.isEmpty()) summary else "$summary · ${down.joinToString(", ") { it.name }}"
    }

    private fun showServicesDialog() {
        if (shownServices.isEmpty()) return
        val lines = shownServices.joinToString("\n") {
            val state = when (ServiceStatus.classify(it.status)) {
                ServiceHealth.RUNNING -> R.string.service_running
                ServiceHealth.WARNING -> R.string.service_warning
                ServiceHealth.DOWN -> R.string.service_down
            }
            "${it.name}: ${getString(state)}"
        }
        AlertDialog.Builder(this, ThemeRes.dialogThemeRes(this, isNightOrEcoVisual()))
            .setTitle(R.string.services_title)
            .setMessage(lines)
            .setPositiveButton(R.string.battery_detail_close, null)
            .show()
    }

    private fun renderActions(actions: List<ActionItem>) {
        val snapshot = SectionRenderTracker.ActionsSnapshot(
            actions = actions,
            inFlightActionIds = inFlightActionIds.toSet()
        )
        if (!renderTracker.shouldRenderActions(snapshot)) return
        val night = isNightOrEcoVisual()
        val list = binding.dashboard.actionsList
        list.removeAllViews()
        for (a in actions) {
            val item = ItemActionBinding.inflate(layoutInflater, list, false)
            ThemeRes.applyMonospaceIfNeeded(this, item.root)
            val running = a.id in inFlightActionIds
            item.actionLabel.text = if (running) "${a.label}…" else a.label
            item.actionLabel.background = ContextCompat.getDrawable(
                this,
                if (night) R.drawable.bg_night_line else R.drawable.bg_flat_action
            )
            item.actionLabel.setTextColor(
                ThemeRes.color(
                    this,
                    if (a.confirmRequired) R.attr.visionDanger else R.attr.visionTextPrimary,
                    night
                )
            )
            item.root.isEnabled = !running
            item.root.isClickable = !running
            item.root.alpha = if (running) 0.45f else 1f
            item.root.setOnClickListener {
                if (a.id in inFlightActionIds) return@setOnClickListener
                if (a.confirmRequired) showActionConfirm(a) else executeAction(a)
            }
            list.addView(item.root)
        }
    }

    private fun showActionConfirm(action: ActionItem) {
        AlertDialog.Builder(this, ThemeRes.dialogThemeRes(this, isNightOrEcoVisual()))
            .setTitle(R.string.action_confirm_title)
            .setMessage(action.label)
            .setPositiveButton(R.string.action_confirm_run) { _, _ -> executeAction(action) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun executeAction(action: ActionItem) {
        val scope = runtimeScope ?: return
        if (!inFlightActionIds.add(action.id)) return
        renderActions(poller?.lastState()?.actions.orEmpty())
        val night = isNightOrEcoVisual()
        showActionFeedback(getString(R.string.action_running), ThemeRes.color(this, R.attr.visionWarning, night))
        scope.launch {
            try {
                val nightNow = isNightOrEcoVisual()
                when (val r = api.executeAction(prefs.homelabBaseUrl, prefs.homelabApiKey, action.id)) {
                    is ApiResult.Success -> {
                        val color = ThemeRes.color(
                            this@MainActivity,
                            if (r.data.ok) R.attr.visionSuccess else R.attr.visionDanger,
                            nightNow
                        )
                        showActionFeedback(r.data.message.ifBlank { action.label }, color)
                        poller?.refreshNow()
                    }
                    is ApiResult.Offline ->
                        showActionFeedback(r.reason, ThemeRes.color(this@MainActivity, R.attr.visionDanger, nightNow))
                    is ApiResult.Error ->
                        showActionFeedback(
                            "HTTP ${r.code}: ${r.message}",
                            ThemeRes.color(this@MainActivity, R.attr.visionDanger, nightNow)
                        )
                }
            } finally {
                inFlightActionIds.remove(action.id)
                if (!isDestroyed && !isFinishing) {
                    renderActions(poller?.lastState()?.actions.orEmpty())
                }
            }
        }
    }

    private val feedbackRunnable = Runnable {
        binding.dashboard.actionFeedbackBanner.visibility = View.GONE
    }

    private fun showActionFeedback(message: String, color: Int) {
        val b = binding.dashboard.actionFeedbackBanner
        b.text = message
        b.setTextColor(color)
        b.visibility = View.VISIBLE
        handler.removeCallbacks(feedbackRunnable)
        handler.postDelayed(feedbackRunnable, FEEDBACK_TIMEOUT_MS)
    }

    // --------------------------------------------------- PC & Medya v2.1

    private fun pushPcMediaState() {
        val selectedId = MediaHostRuntime.getSelectedDeviceId() ?: prefs.selectedPcDeviceId.ifBlank { null }
        pcMediaController.updateState(mediaSnapshot, connectedPcs, selectedId)
    }

    companion object {
        private const val STATE_NIGHT_OVERRIDE = "nightOverride"
        private const val STATE_IN_WINDOW = "nightInWindow"
        const val EXTRA_NIGHT_ACTIVE = "extra_night_active"

        /** Ayarlar ekranındaki raydan seçilen sekme; dönüşte uygulanır. */
        var requestedMode: ScreenMode? = null
        const val FEEDBACK_TIMEOUT_MS = 5000L
        const val TOP_BAR_AUTO_HIDE_MS = 6000L
        private const val RAIL_WIDTH_DP = 88
        private const val RAIL_ANIM_MS = 200L
        private const val EDGE_HANDLE_ALPHA_DAY = 0.55f
        private const val EDGE_HANDLE_ALPHA_NIGHT = 0.40f
    }
}
