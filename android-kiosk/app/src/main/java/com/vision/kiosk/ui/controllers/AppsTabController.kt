package com.vision.kiosk.ui.controllers

import android.util.TypedValue
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.Drawable
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.os.Build
import android.os.SystemClock
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.vision.kiosk.R
import com.vision.kiosk.data.AppShortcutsRegistry
import com.vision.kiosk.data.HomelabAppDiscoverer
import com.vision.kiosk.data.VisionPrefs
import com.vision.kiosk.model.AppShortcut
import com.vision.kiosk.model.HomelabState
import com.vision.kiosk.ui.AppsCardRenderState
import com.vision.kiosk.ui.PackageInstallCache
import com.vision.kiosk.ui.ThemeRes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * Uygulamalar sekmesi kontrolörü (Vision v2.1).
 * - Video & Medya kartları önce kurulu native uygulamayı açar (Jellyfin/Findroid, SmartTube/NewPipe/LibreTube).
 * - Web uygulamaları sıfır boşta RAM/CPU prensibiyle programatik, talep üzerine (on-demand)
 *   WebView oluşturur ve kapatıldığında / sekme değiştiğinde / `onStop()` olduğunda tamamen yok eder.
 * - v2.1: uyuyan `*arr` servisleri için hata/yeniden deneme katmanı, HTML5 tam ekran `keepScreenOn`,
 *   Gece Modu `color-scheme: dark` enjeksiyonu ve `+ Kısayol Ekle` / uzun basışla silme UI.
 */
class AppsTabController(
    private val root: View,
    private val prefs: VisionPrefs,
    private val discoverer: HomelabAppDiscoverer = HomelabAppDiscoverer()
) {
    private val context: Context = root.context
    private val density: Float = context.resources.displayMetrics.density
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val contentColumn: LinearLayout = root.findViewById(R.id.appsContentColumn)
    private val pinnedDivider: View = root.findViewById(R.id.appsPinnedDivider)
    private val btnAddShortcut: TextView = root.findViewById(R.id.btnAddAppShortcut)
    private val videoContainer: LinearLayout = root.findViewById(R.id.appsVideoContainer)
    private val btnScanHomelab: TextView = root.findViewById(R.id.btnScanHomelabApps)
    private val homelabContainer: LinearLayout = root.findViewById(R.id.appsHomelabContainer)
    private val homelabEmptyText: TextView = root.findViewById(R.id.appsHomelabEmptyText)
    private val statusBanner: TextView = root.findViewById(R.id.appsStatusBanner)

    private val webOverlay: LinearLayout = root.findViewById(R.id.appsWebViewOverlay)
    private val webTopBar: LinearLayout = root.findViewById(R.id.appsWebTopBar)
    private val webTopDivider: View = root.findViewById(R.id.appsWebTopDivider)
    private val btnWebBack: ImageButton = root.findViewById(R.id.btnWebBack)
    private val btnWebReload: ImageButton = root.findViewById(R.id.btnWebReload)
    private val webTitle: TextView = root.findViewById(R.id.appsWebTitle)
    private val webUrl: TextView = root.findViewById(R.id.appsWebUrl)
    private val btnWebNightBypass: TextView = root.findViewById(R.id.btnWebNightBypass)
    private val btnWebClose: ImageButton = root.findViewById(R.id.btnWebClose)
    private val webProgressBar: ProgressBar = root.findViewById(R.id.appsWebProgressBar)
    private val webContainer: FrameLayout = root.findViewById(R.id.appsWebContainer)
    private val webErrorOverlay: LinearLayout = root.findViewById(R.id.appsWebErrorOverlay)
    private val webErrorIcon: ImageView = root.findViewById(R.id.appsWebErrorIcon)
    private val webErrorTitle: TextView = root.findViewById(R.id.appsWebErrorTitle)
    private val webErrorSubtitle: TextView = root.findViewById(R.id.appsWebErrorSubtitle)
    private val webErrorDetail: TextView = root.findViewById(R.id.appsWebErrorDetail)
    private val btnWebRetry: TextView = root.findViewById(R.id.btnWebRetry)
    private val webFullscreenContainer: FrameLayout = root.findViewById(R.id.appsWebFullscreenContainer)

    private var currentHost: String = AppShortcutsRegistry.normalizeHost(prefs.lowLevelHost)
    private var currentCustomJson: String = prefs.customAppShortcutsJson
    private var homelabApiConnected: Boolean = false
    private var apiDiscoveredApps: List<AppShortcut> = emptyList()
    private var probedApps: List<AppShortcut> = emptyList()
    private var isScanningHomelab: Boolean = false
    private var lastScanElapsedMs: Long = 0L
    private var lastScannedHost: String = ""
    private var scanJob: Job? = null
    private var nightActive: Boolean = false
    private var nightDimBypassed: Boolean = false
    private val renderState = AppsCardRenderState()
    private val packageCache = PackageInstallCache(::queryPackageInstalled)
    private var packageReceiverRegistered: Boolean = false

    private val packageReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_PACKAGE_ADDED,
                Intent.ACTION_PACKAGE_REMOVED,
                Intent.ACTION_PACKAGE_REPLACED -> invalidatePackageCache()
            }
        }
    }

    private var activeWebView: WebView? = null
    private var activeShortcutUrl: String = ""
    private var customFullscreenView: View? = null
    private var customFullscreenCallback: WebChromeClient.CustomViewCallback? = null

    private val hideStatusRunnable = Runnable {
        statusBanner.visibility = View.GONE
    }

    /** Gece modu karartmasının WebView için geçici olarak bırakıldığını MainActivity'e bildirir. */
    var onNightDimBypassChanged: ((Boolean) -> Unit)? = null

    init {
        btnAddShortcut.setOnClickListener { showAddShortcutDialog() }
        btnScanHomelab.setOnClickListener { triggerDiscovery(force = true) }
        btnWebBack.setOnClickListener {
            val wv = activeWebView ?: return@setOnClickListener
            if (wv.canGoBack()) {
                hideWebError()
                wv.goBack()
            } else {
                destroyWebView()
            }
        }
        btnWebReload.setOnClickListener {
            reloadActiveWebView()
        }
        btnWebRetry.setOnClickListener {
            reloadActiveWebView()
        }
        btnWebClose.setOnClickListener {
            destroyWebView()
        }
        btnWebNightBypass.setOnClickListener {
            setNightDimBypassed(!nightDimBypassed)
        }
        applyTheme()
    }

    fun onStart() {
        registerPackageReceiver()
    }

    fun onResume(host: String, customJson: String, connected: Boolean, state: HomelabState?) {
        packageCache.invalidate()
        val normalizedHost = AppShortcutsRegistry.normalizeHost(host)
        if (normalizedHost != currentHost) {
            currentHost = normalizedHost
            probedApps = emptyList()
            lastScanElapsedMs = 0L
        }
        currentCustomJson = customJson
        homelabApiConnected = connected
        apiDiscoveredApps = if (connected) AppShortcutsRegistry.fromHomelabState(state) else emptyList()
        requestRebuildCards()
    }

    fun invalidatePackageCache() {
        packageCache.invalidate()
        requestRebuildCards()
    }

    fun onHostChanged(host: String) {
        val normalized = AppShortcutsRegistry.normalizeHost(host)
        if (normalized == currentHost) return
        currentHost = normalized
        probedApps = emptyList()
        lastScanElapsedMs = 0L
        requestRebuildCards()
        if (renderState.isTabVisible) {
            triggerDiscovery(force = true)
        }
    }

    fun onCustomShortcutsChanged(json: String) {
        if (json == currentCustomJson) return
        currentCustomJson = json
        requestRebuildCards()
    }

    fun onHomelabStateChanged(connected: Boolean, state: HomelabState?) {
        val newApps = if (connected) AppShortcutsRegistry.fromHomelabState(state) else emptyList()
        if (homelabApiConnected == connected && apiDiscoveredApps == newApps) return
        homelabApiConnected = connected
        apiDiscoveredApps = newApps
        requestRebuildCards()
    }

    fun triggerDiscovery(force: Boolean = false) {
        val rawHost = prefs.lowLevelHost.trim()
        if (rawHost.isEmpty()) {
            scanJob?.cancel()
            scanJob = null
            isScanningHomelab = false
            probedApps = emptyList()
            lastScannedHost = ""
            lastScanElapsedMs = 0L
            requestRebuildCards()
            return
        }
        val now = SystemClock.elapsedRealtime()
        val hostChanged = rawHost != lastScannedHost
        if (!force && !hostChanged && lastScanElapsedMs > 0L && (now - lastScanElapsedMs) < SCAN_COOLDOWN_MS) {
            return
        }
        scanJob?.cancel()
        lastScannedHost = rawHost
        lastScanElapsedMs = now
        isScanningHomelab = true
        requestRebuildCards()
        scanJob = scope.launch {
            val found = discoverer.discoverReachable(rawHost)
            if (prefs.lowLevelHost.trim() != rawHost) return@launch
            probedApps = found
            isScanningHomelab = false
            requestRebuildCards()
        }
    }

    fun onTabShown() {
        val latestHost = AppShortcutsRegistry.normalizeHost(prefs.lowLevelHost)
        val latestCustom = prefs.customAppShortcutsJson
        var configChanged = false
        if (latestHost != currentHost) {
            currentHost = latestHost
            probedApps = emptyList()
            lastScanElapsedMs = 0L
            configChanged = true
        }
        if (latestCustom != currentCustomJson) {
            currentCustomJson = latestCustom
            configChanged = true
        }
        val gridCols = computeGridColumns()
        if (renderState.onTabShown(gridCols = gridCols, configChanged = configChanged)) {
            rebuildCards()
        }
        triggerDiscovery(force = false)
    }

    fun onTabHidden() {
        renderState.onTabHidden()
        destroyWebView()
    }

    fun onStop() {
        unregisterPackageReceiver()
        destroyWebView()
    }

    fun release() {
        unregisterPackageReceiver()
        scanJob?.cancel()
        scanJob = null
        scope.cancel()
        root.removeCallbacks(hideStatusRunnable)
        destroyWebView()
    }

    private fun registerPackageReceiver() {
        if (packageReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }
        ContextCompat.registerReceiver(
            context,
            packageReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        packageReceiverRegistered = true
    }

    private fun unregisterPackageReceiver() {
        if (!packageReceiverRegistered) return
        packageReceiverRegistered = false
        try {
            context.unregisterReceiver(packageReceiver)
        } catch (_: IllegalArgumentException) {
            // Receiver was already unregistered.
        }
    }

    private fun requestRebuildCards() {
        if (renderState.requestRebuild()) {
            rebuildCards()
        }
    }

    private fun computeGridColumns(): Int {
        val screenWidthDp = context.resources.configuration.screenWidthDp
        return when {
            screenWidthDp >= 1100 -> 5
            screenWidthDp >= 820 -> 4
            else -> 3
        }
    }

    fun isWebViewOpen(): Boolean = activeWebView != null || webOverlay.visibility == View.VISIBLE

    fun isNightDimBypassed(): Boolean = nightDimBypassed && activeWebView != null && nightActive

    fun handleBackPressed(): Boolean {
        if (customFullscreenView != null) {
            hideFullscreenView()
            return true
        }
        val wv = activeWebView ?: return false
        if (wv.canGoBack()) {
            hideWebError()
            wv.goBack()
        } else {
            destroyWebView()
        }
        return true
    }

    fun applyTheme() {
        val bg = ThemeRes.color(context, R.attr.visionBackground)
        val topBg = ThemeRes.color(context, R.attr.visionTopBarBg)
        val divider = ThemeRes.color(context, R.attr.visionDividerColor)
        val textPrimary = ThemeRes.color(context, R.attr.visionTextPrimary)
        val textSecondary = ThemeRes.color(context, R.attr.visionTextSecondary)
        val textMuted = ThemeRes.color(context, R.attr.visionTextMuted)
        val accent = ThemeRes.color(context, R.attr.visionAccent)
        val warning = ThemeRes.color(context, R.attr.visionWarning)
        val danger = ThemeRes.color(context, R.attr.visionDanger)

        webOverlay.setBackgroundColor(bg)
        webTopBar.setBackgroundColor(topBg)
        webTopDivider.setBackgroundColor(divider)
        webTitle.setTextColor(textPrimary)
        webUrl.setTextColor(textMuted)
        webProgressBar.progressTintList = ColorStateList.valueOf(accent)

        btnWebBack.background = ThemeRes.drawable(context, R.attr.visionButtonDrawable)
        btnWebBack.imageTintList = ColorStateList.valueOf(textPrimary)
        btnWebReload.background = ThemeRes.drawable(context, R.attr.visionButtonDrawable)
        btnWebReload.imageTintList = ColorStateList.valueOf(textPrimary)
        btnWebClose.background = ThemeRes.drawable(context, R.attr.visionDangerButtonDrawable)
        btnWebClose.imageTintList = ColorStateList.valueOf(danger)

        webErrorOverlay.setBackgroundColor(bg)
        webErrorIcon.imageTintList = ColorStateList.valueOf(if (nightActive) nightPrimary() else warning)
        webErrorTitle.setTextColor(if (nightActive) nightPrimary() else textPrimary)
        webErrorSubtitle.setTextColor(if (nightActive) nightSecondary() else textSecondary)
        webErrorDetail.setTextColor(if (nightActive) nightMuted() else textMuted)
        btnWebRetry.background = if (nightActive) {
            ContextCompat.getDrawable(context, R.drawable.bg_night_line_strong)
        } else {
            ThemeRes.drawable(context, R.attr.visionPrimaryButtonDrawable)
        }
        btnWebRetry.setTextColor(
            if (nightActive) nightPrimary() else ThemeRes.color(context, R.attr.visionPrimaryButtonTextColor)
        )

        pinnedDivider.setBackgroundColor(if (nightActive) nightMuted() else divider)
        homelabEmptyText.setTextColor(if (nightActive) nightMuted() else textMuted)
        btnScanHomelab.background = if (nightActive) {
            ContextCompat.getDrawable(context, R.drawable.bg_night_flat)
        } else {
            ThemeRes.drawable(context, R.attr.visionButtonDrawable)
        }
        btnScanHomelab.setTextColor(if (nightActive) nightPrimary() else textSecondary)

        btnAddShortcut.background = if (nightActive) {
            ContextCompat.getDrawable(context, R.drawable.bg_night_flat)
        } else {
            ThemeRes.drawable(context, R.attr.visionButtonDrawable)
        }
        btnAddShortcut.setTextColor(if (nightActive) nightPrimary() else accent)

        updateNightBypassButtonUi()
        requestRebuildCards()
    }

    fun applyNightMode(enabled: Boolean) {
        val changed = nightActive != enabled
        nightActive = enabled
        if (!enabled) {
            setNightDimBypassed(false)
        }
        updateNightBypassButtonUi()
        if (changed) {
            applyTheme()
        }
        activeWebView?.let { injectColorSchemeHint(it) }
        contentColumn.alpha = if (enabled) 0.72f else 1.0f
    }

    private fun setNightDimBypassed(bypassed: Boolean) {
        val effective = bypassed && nightActive && activeWebView != null
        val changed = effective != nightDimBypassed
        nightDimBypassed = effective
        updateNightBypassButtonUi()
        activeWebView?.let { injectColorSchemeHint(it) }
        if (changed) {
            onNightDimBypassChanged?.invoke(effective)
        }
    }

    private fun updateNightBypassButtonUi() {
        btnWebNightBypass.visibility = if (nightActive) View.VISIBLE else View.GONE
        if (nightDimBypassed) {
            btnWebNightBypass.background = ThemeRes.drawable(context, R.attr.visionPillActiveDrawable)
            btnWebNightBypass.setTextColor(ThemeRes.color(context, R.attr.visionPillActiveTextColor))
            btnWebNightBypass.setText(R.string.apps_web_night_bypass_on)
        } else {
            btnWebNightBypass.background = ThemeRes.drawable(context, R.attr.visionPillInactiveDrawable)
            btnWebNightBypass.setTextColor(ThemeRes.color(context, R.attr.visionTextSecondary))
            btnWebNightBypass.setText(R.string.apps_web_night_bypass)
        }
    }

    private fun rebuildCards() {
        val dynamicHomelab = AppShortcutsRegistry.mergeDynamicHomelabApps(apiDiscoveredApps, probedApps)
        val shortcuts = AppShortcutsRegistry.buildShortcuts(
            lowLevelHost = currentHost,
            customShortcutsJson = currentCustomJson,
            dynamicHomelabApps = dynamicHomelab
        )
        val videoList = shortcuts.filter { it.category == AppShortcutsRegistry.CATEGORY_VIDEO }
        val homelabList = shortcuts.filter { it.category == AppShortcutsRegistry.CATEGORY_HOMELAB }
        val customList = shortcuts.filter {
            it.id !in BUILT_IN_IDS && it.category != AppShortcutsRegistry.CATEGORY_HOMELAB
        }

        val gridCols = computeGridColumns()

        populateGrid(videoContainer, videoList, columns = 2, pinned = true)

        // Sunucudakiler ve özel kısayollar tek ızgarada.
        val others = homelabList + customList
        homelabContainer.visibility = if (others.isEmpty()) View.GONE else View.VISIBLE
        populateGrid(homelabContainer, others, gridCols, pinned = false)
        if (homelabList.isEmpty()) {
            homelabEmptyText.visibility = View.VISIBLE
            homelabEmptyText.setText(
                when {
                    isScanningHomelab -> R.string.apps_homelab_scanning
                    homelabApiConnected -> R.string.apps_homelab_empty
                    else -> R.string.apps_homelab_disconnected
                }
            )
        } else {
            homelabEmptyText.visibility = View.GONE
        }
        renderState.onCardsRebuilt(gridCols)
    }

    private fun populateGrid(
        container: LinearLayout,
        items: List<AppShortcut>,
        columns: Int,
        pinned: Boolean
    ) {
        container.removeAllViews()
        items.chunked(columns).forEachIndexed { rowIdx, rowItems ->
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    if (rowIdx > 0) topMargin = dp(24)
                }
            }
            for (c in 0 until columns) {
                val cell = rowItems.getOrNull(c)?.let { createTile(it, pinned) } ?: View(context)
                val height = if (c < rowItems.size) ViewGroup.LayoutParams.WRAP_CONTENT else 0
                row.addView(cell, LinearLayout.LayoutParams(0, height, 1f))
            }
            container.addView(row)
        }
    }

    /** Kutusuz uygulama karosu: büyük çizgi simge (yoksa baş harf) ve ad. */
    private fun createTile(shortcut: AppShortcut, pinned: Boolean): View {
        val resolvedPkg = if (shortcut.nativePackages.isNotEmpty()) {
            AppShortcutsRegistry.resolveNativePackage(shortcut, ::isPackageInstalled)
        } else {
            null
        }
        val color = if (nightActive) nightPrimary() else ThemeRes.color(context, R.attr.visionTextPrimary)
        val iconSize = dp(if (pinned) 64 else 46)

        val tile = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(8), dp(6), dp(8), dp(6))
            isClickable = true
            isFocusable = true
            foreground = selectableForeground()
            setOnClickListener { onShortcutClicked(shortcut, resolvedPkg) }
            if (shortcut.id !in BUILT_IN_IDS && shortcut.category != AppShortcutsRegistry.CATEGORY_HOMELAB) {
                setOnLongClickListener {
                    showDeleteCustomShortcutDialog(shortcut)
                    true
                }
            }
        }

        // Özel kısayollar ve API servisleri simgesini addan da bulabilir.
        val iconRes = iconResForKey(shortcut.iconKey).takeIf { it != 0 }
            ?: iconResForKey(shortcut.title.substringBefore(' '))
        val iconView: View = if (iconRes != 0) {
            ImageView(context).apply {
                setImageResource(iconRes)
                imageTintList = ColorStateList.valueOf(color)
            }
        } else {
            TextView(context).apply {
                text = shortcut.title.take(1).uppercase()
                gravity = Gravity.CENTER
                includeFontPadding = false
                setTextSize(TypedValue.COMPLEX_UNIT_PX, iconSize * 0.4f)
                setTextColor(color)
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setStroke(dp(2), color)
                }
            }
        }
        // Baş harf halkası, çizgi simgelerin görünen boyutuyla aynı dursun.
        val inset = if (iconRes != 0) 0 else iconSize / 10
        tile.addView(iconView, LinearLayout.LayoutParams(iconSize - 2 * inset, iconSize - 2 * inset).apply {
            setMargins(inset, inset, inset, inset)
        })

        tile.addView(TextView(context).apply {
            text = shortcut.title
            textSize = if (pinned) 18f else 15f
            setTextColor(color)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(10) })

        return tile
    }

    private fun selectableForeground(): Drawable? {
        val value = TypedValue()
        context.theme.resolveAttribute(android.R.attr.selectableItemBackground, value, true)
        return ContextCompat.getDrawable(context, value.resourceId)
    }

    private fun showAddShortcutDialog() {
        val form = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(4))
        }
        val titleEdit = EditText(context).apply {
            hint = context.getString(R.string.apps_add_shortcut_name_hint)
            setSingleLine(true)
            minHeight = dp(48)
        }
        val urlEdit = EditText(context).apply {
            hint = context.getString(R.string.apps_add_shortcut_url_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine(true)
            minHeight = dp(48)
        }
        val subtitleEdit = EditText(context).apply {
            hint = context.getString(R.string.apps_add_shortcut_subtitle_hint)
            setSingleLine(true)
            minHeight = dp(48)
        }
        form.addView(titleEdit)
        form.addView(urlEdit)
        form.addView(subtitleEdit)

        AlertDialog.Builder(context, ThemeRes.resId(context, R.attr.visionDialogTheme))
            .setTitle(R.string.apps_add_shortcut_title)
            .setView(form)
            .setPositiveButton(R.string.apps_add_shortcut_save) { _, _ ->
                val title = titleEdit.text?.toString()?.trim().orEmpty()
                val url = urlEdit.text?.toString()?.trim().orEmpty()
                val subtitle = subtitleEdit.text?.toString()?.trim().orEmpty()
                if (title.isEmpty() || !AppShortcutsRegistry.isAllowedUrl(url)) {
                    showStatus(context.getString(R.string.apps_add_shortcut_invalid))
                    return@setPositiveButton
                }
                addCustomShortcut(title, url, subtitle)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun addCustomShortcut(title: String, url: String, subtitle: String) {
        val existing = AppShortcutsRegistry.parseCustomShortcuts(currentCustomJson)
        val id = "custom_${System.currentTimeMillis()}"
        val newEntry = AppShortcut(
            id = id,
            title = title,
            subtitle = subtitle.ifEmpty { url },
            url = url,
            category = AppShortcutsRegistry.CATEGORY_CUSTOM,
            iconKey = "web"
        )
        saveCustomShortcuts(existing + newEntry)
    }

    private fun showDeleteCustomShortcutDialog(shortcut: AppShortcut) {
        if (shortcut.id in BUILT_IN_IDS) return
        AlertDialog.Builder(context, ThemeRes.resId(context, R.attr.visionDialogTheme))
            .setTitle(R.string.apps_delete_shortcut_title)
            .setMessage(context.getString(R.string.apps_delete_shortcut_msg_fmt, shortcut.title))
            .setPositiveButton(R.string.apps_delete_shortcut_confirm) { _, _ ->
                val remaining = AppShortcutsRegistry.parseCustomShortcuts(currentCustomJson)
                    .filterNot { it.id == shortcut.id }
                saveCustomShortcuts(remaining)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun saveCustomShortcuts(items: List<AppShortcut>) {
        val arr = JSONArray()
        for (item in items) {
            arr.put(
                JSONObject()
                    .put("id", item.id)
                    .put("title", item.title)
                    .put("subtitle", item.subtitle)
                    .put("url", item.url)
                    .put("category", item.category)
                    .put("iconKey", item.iconKey)
            )
        }
        val json = arr.toString()
        currentCustomJson = json
        prefs.customAppShortcutsJson = json
        requestRebuildCards()
    }

    private fun onShortcutClicked(shortcut: AppShortcut, resolvedPkg: String?) {
        if (resolvedPkg != null) {
            val launched = launchNativePackage(resolvedPkg)
            if (launched) return
            showStatus(context.getString(R.string.apps_launch_failed_fmt, shortcut.title))
        }
        openWebView(shortcut)
    }

    private fun isPackageInstalled(pkg: String): Boolean = packageCache.isInstalled(pkg)

    private fun queryPackageInstalled(pkg: String): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    pkg,
                    PackageManager.PackageInfoFlags.of(0)
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(pkg, 0)
            }
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
    }

    private fun launchNativePackage(pkg: String): Boolean {
        val intent = context.packageManager.getLaunchIntentForPackage(pkg) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(intent)
            true
        } catch (_: Throwable) {
            false
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun openWebView(shortcut: AppShortcut) {
        if (!AppShortcutsRegistry.isAllowedUrl(shortcut.url)) {
            showStatus(context.getString(R.string.apps_invalid_url))
            return
        }
        destroyWebView()
        activeShortcutUrl = shortcut.url
        hideWebError()

        val wv = WebView(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(ThemeRes.color(context, R.attr.visionBackground))
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                mediaPlaybackRequiresUserGesture = false
                allowFileAccess = false
                allowContentAccess = false
                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                setSupportZoom(true)
                builtInZoomControls = true
                displayZoomControls = false
                loadWithOverviewMode = true
                useWideViewPort = true
            }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?
                ): Boolean {
                    val urlStr = request?.url?.toString().orEmpty()
                    return !AppShortcutsRegistry.isAllowedUrl(urlStr)
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    webUrl.text = url.orEmpty()
                    btnWebBack.alpha = if (view?.canGoBack() == true) 1.0f else 0.45f
                    if (view != null) {
                        injectColorSchemeHint(view)
                    }
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?
                ) {
                    if (request?.isForMainFrame == true) {
                        val desc = error?.description?.toString().orEmpty()
                        showWebError(desc)
                    }
                }

                override fun onReceivedHttpError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    errorResponse: WebResourceResponse?
                ) {
                    if (request?.isForMainFrame == true) {
                        val code = errorResponse?.statusCode ?: return
                        if (code >= 500) {
                            showWebError("HTTP $code")
                        }
                    }
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onReceivedTitle(view: WebView?, title: String?) {
                    if (!title.isNullOrBlank()) {
                        webTitle.text = title
                    }
                }

                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    if (newProgress in 1..99) {
                        webProgressBar.visibility = View.VISIBLE
                        webProgressBar.progress = newProgress
                    } else {
                        webProgressBar.visibility = View.GONE
                    }
                }

                override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                    if (view == null) return
                    if (customFullscreenView != null) {
                        callback?.onCustomViewHidden()
                        return
                    }
                    customFullscreenView = view
                    customFullscreenCallback = callback
                    webFullscreenContainer.keepScreenOn = true
                    webFullscreenContainer.removeAllViews()
                    webFullscreenContainer.addView(
                        view,
                        FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                    )
                    webFullscreenContainer.visibility = View.VISIBLE
                }

                override fun onHideCustomView() {
                    hideFullscreenView()
                }
            }
        }

        activeWebView = wv
        webTitle.text = shortcut.title
        webUrl.text = shortcut.url
        btnWebBack.alpha = 0.45f
        webProgressBar.progress = 0
        webProgressBar.visibility = View.VISIBLE
        webContainer.removeAllViews()
        webContainer.addView(wv)
        webOverlay.visibility = View.VISIBLE
        updateNightBypassButtonUi()
        wv.loadUrl(shortcut.url)
    }

    private fun reloadActiveWebView() {
        val wv = activeWebView ?: return
        hideWebError()
        if (wv.url.isNullOrBlank() || wv.url == "about:blank") {
            if (AppShortcutsRegistry.isAllowedUrl(activeShortcutUrl)) {
                wv.loadUrl(activeShortcutUrl)
            }
        } else {
            wv.reload()
        }
    }

    private fun showWebError(detail: String) {
        webProgressBar.visibility = View.GONE
        if (detail.isNotBlank()) {
            webErrorDetail.text = context.getString(R.string.apps_web_error_detail_fmt, detail)
            webErrorDetail.visibility = View.VISIBLE
        } else {
            webErrorDetail.visibility = View.GONE
        }
        webErrorOverlay.visibility = View.VISIBLE
    }

    private fun hideWebError() {
        webErrorOverlay.visibility = View.GONE
        webErrorDetail.text = ""
    }

    private fun injectColorSchemeHint(wv: WebView) {
        val enableDark = nightActive && !nightDimBypassed
        val js = if (enableDark) {
            "(function(){try{var d=document.documentElement;d.style.colorScheme='dark';if(!document.getElementById('__vision_night')){var s=document.createElement('style');s.id='__vision_night';s.textContent='html,body{background:#09090b!important;color-scheme:dark!important;}';document.head.appendChild(s);}}catch(e){}})();"
        } else {
            "(function(){try{var s=document.getElementById('__vision_night');if(s)s.remove();document.documentElement.style.colorScheme='';}catch(e){}})();"
        }
        try {
            wv.evaluateJavascript(js, null)
        } catch (_: Throwable) {
        }
    }

    private fun hideFullscreenView() {
        webFullscreenContainer.keepScreenOn = false
        val view = customFullscreenView ?: return
        val callback = customFullscreenCallback
        customFullscreenView = null
        customFullscreenCallback = null
        webFullscreenContainer.removeView(view)
        webFullscreenContainer.visibility = View.GONE
        try {
            callback?.onCustomViewHidden()
        } catch (_: Throwable) {
        }
    }

    /**
     * WebView'i bellekten ve CPU'dan kesin olarak temizler:
     * `stopLoading` -> `loadUrl("about:blank")` -> `clearHistory` -> `removeAllViews` -> `destroy`.
     */
    fun destroyWebView() {
        hideFullscreenView()
        hideWebError()
        activeShortcutUrl = ""
        val wv = activeWebView
        activeWebView = null
        if (wv != null) {
            try {
                wv.stopLoading()
                wv.loadUrl("about:blank")
                wv.clearHistory()
            } catch (_: Throwable) {
            }
            webContainer.removeAllViews()
            try {
                wv.destroy()
            } catch (_: Throwable) {
            }
        } else {
            webContainer.removeAllViews()
        }
        webProgressBar.visibility = View.GONE
        webOverlay.visibility = View.GONE
        if (nightDimBypassed) {
            nightDimBypassed = false
            updateNightBypassButtonUi()
            onNightDimBypassChanged?.invoke(false)
        }
    }

    private fun showStatus(message: String) {
        statusBanner.text = message
        statusBanner.visibility = View.VISIBLE
        root.removeCallbacks(hideStatusRunnable)
        root.postDelayed(hideStatusRunnable, 3_500L)
    }

    /** 0: hazır simge yok, baş harf çizilir. */
    private fun iconResForKey(iconKey: String): Int = when (iconKey.lowercase()) {
        "jellyfin" -> R.drawable.ic_app_jellyfin
        "youtube" -> R.drawable.ic_app_youtube
        "adguard" -> R.drawable.ic_app_adguard
        "grafana" -> R.drawable.ic_app_grafana
        "portainer" -> R.drawable.ic_app_portainer
        "bazarr" -> R.drawable.ic_app_bazarr
        "sonarr" -> R.drawable.ic_app_sonarr
        "radarr" -> R.drawable.ic_app_radarr
        else -> 0
    }

    private fun nightPrimary(): Int = ContextCompat.getColor(context, R.color.night_amber_primary)
    private fun nightSecondary(): Int = ContextCompat.getColor(context, R.color.night_amber_secondary)
    private fun nightMuted(): Int = ContextCompat.getColor(context, R.color.night_amber_muted)

    private fun dp(value: Int): Int = (value * density).toInt()

    companion object {
        private const val SCAN_COOLDOWN_MS = 15_000L
        private val BUILT_IN_IDS: Set<String> = setOf("jellyfin", "youtube")
    }
}
