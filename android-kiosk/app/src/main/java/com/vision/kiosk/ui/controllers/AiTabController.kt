package com.vision.kiosk.ui.controllers

import android.net.Uri
import android.content.ActivityNotFoundException
import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.text.InputType
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.vision.kiosk.R
import com.vision.kiosk.data.AiChatStore
import com.vision.kiosk.data.AiProfileStore
import com.vision.kiosk.data.ApiResult
import com.vision.kiosk.data.AppShortcutsRegistry
import com.vision.kiosk.data.OpenAiChatClient
import com.vision.kiosk.data.VisionPrefs
import com.vision.kiosk.model.AiProfile
import com.vision.kiosk.model.ChatMessage
import com.vision.kiosk.model.VisualProfile
import com.vision.kiosk.ui.AiMessageFormatter
import com.vision.kiosk.ui.FormatSpan
import com.vision.kiosk.ui.SplitAiContent
import com.vision.kiosk.ui.ThemeRes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * AI sekmesi kontrolörü (v2.1):
 * - Çoklu OpenAI-uyumlu profil & model seçici (`/v1/models`)
 * - Streaming sohbet + birleştirilmiş yeniden çizim (`BALANCED`: 100ms, `RICH`: 80ms) + arka plan ayrıştırma
 * - Katlanabilir `<think>` / `reasoning_content` düşünme süreci kutusu (TTS yalnızca `answerText` okur!)
 * - Otomatik kaydırma duraklatma + `↓` en alta git butonu
 * - Hızlı komut çipleri (`Özetle`, `Çevir`, `Kod`, `İş Notu`) + `Sohbeti Kopyala`
 * - Bas-Konuş (PTT) `SpeechRecognizer` (`tr-TR`, sürekli dinleme YOK)
 * - Saf siyah + sıcak kehribar gece modu
 */
class AiTabController(
    private val context: Context,
    private val rootView: View,
    private val prefs: VisionPrefs,
    private val onRequestAudioPermission: () -> Unit,
    private val chatClient: OpenAiChatClient = OpenAiChatClient(),
    private val profileStore: AiProfileStore = AiProfileStore.fromPrefs(prefs),
    private val chatStore: AiChatStore = AiChatStore.fromPrefs(prefs)
) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val aiRoot: View = rootView
    private val hub: View = rootView.findViewById(R.id.aiHubPage)
    private val hubIcons: ViewGroup = rootView.findViewById(R.id.aiHub)
    private val agentsPane = AiAgentsPane(context, rootView)
    private val content: View = rootView.findViewById(R.id.aiContent)
    private val btnHubBack: ImageButton = rootView.findViewById(R.id.btnAiHubBack)
    private val btnModeHermes: TextView = rootView.findViewById(R.id.btnAiModeHermes)
    private val btnModeNative: TextView = rootView.findViewById(R.id.btnAiModeNative)
    private val hermesControls: View = rootView.findViewById(R.id.aiHermesControls)
    private val hermesUrlChip: TextView = rootView.findViewById(R.id.aiHermesUrlChip)
    private val btnHermesBack: ImageButton = rootView.findViewById(R.id.btnAiHermesBack)
    private val btnHermesReload: ImageButton = rootView.findViewById(R.id.btnAiHermesReload)
    private val hermesContainer: FrameLayout = rootView.findViewById(R.id.aiHermesContainer)
    private val hermesWebHost: FrameLayout = rootView.findViewById(R.id.aiHermesWebHost)
    private val hermesProgressBar: ProgressBar = rootView.findViewById(R.id.aiHermesProgressBar)
    private val hermesErrorOverlay: LinearLayout = rootView.findViewById(R.id.aiHermesErrorOverlay)
    private val hermesErrorIcon: ImageView = rootView.findViewById(R.id.aiHermesErrorIcon)
    private val hermesErrorTitle: TextView = rootView.findViewById(R.id.aiHermesErrorTitle)
    private val hermesErrorSubtitle: TextView = rootView.findViewById(R.id.aiHermesErrorSubtitle)
    private val hermesErrorDetail: TextView = rootView.findViewById(R.id.aiHermesErrorDetail)
    private val btnHermesRetry: TextView = rootView.findViewById(R.id.btnAiHermesRetry)
    private val btnHermesChangeUrl: TextView = rootView.findViewById(R.id.btnAiHermesChangeUrl)
    private val nativeContainer: View = rootView.findViewById(R.id.aiNativeContainer)
    private val topControlsScroll: View = rootView.findViewById(R.id.aiTopControlsScroll)
    private val profileSpinner: Spinner = rootView.findViewById(R.id.aiProfileSpinner)
    private val modelSpinner: Spinner = rootView.findViewById(R.id.aiModelSpinner)
    private val btnRefreshModels: ImageButton = rootView.findViewById(R.id.btnAiRefreshModels)
    private val btnTtsToggle: TextView = rootView.findViewById(R.id.btnAiTtsToggle)
    private val btnCopyAll: TextView = rootView.findViewById(R.id.btnAiCopyAll)
    private val btnNewChat: TextView = rootView.findViewById(R.id.btnAiNewChat)
    private val statusBanner: TextView = rootView.findViewById(R.id.aiStatusBanner)
    private val chatList: RecyclerView = rootView.findViewById(R.id.aiChatList)
    private val emptyState: View = rootView.findViewById(R.id.aiEmptyState)
    private val emptyTitle: TextView = rootView.findViewById(R.id.aiEmptyTitle)
    private val emptySubtitle: TextView = rootView.findViewById(R.id.aiEmptySubtitle)
    private val btnJumpBottom: TextView = rootView.findViewById(R.id.btnAiJumpBottom)
    private val btnChipSummarize: TextView = rootView.findViewById(R.id.btnAiChipSummarize)
    private val btnChipTranslate: TextView = rootView.findViewById(R.id.btnAiChipTranslate)
    private val btnChipCode: TextView = rootView.findViewById(R.id.btnAiChipCode)
    private val btnChipWorkNote: TextView = rootView.findViewById(R.id.btnAiChipWorkNote)
    private val inputBar: View = rootView.findViewById(R.id.aiInputBar)
    private val btnMic: ImageButton = rootView.findViewById(R.id.btnAiMic)
    private val inputEdit: EditText = rootView.findViewById(R.id.aiInputEdit)
    private val btnSendOrStop: ImageButton = rootView.findViewById(R.id.btnAiSendOrStop)

    private val quickChips: List<TextView> by lazy {
        listOf(btnChipSummarize, btnChipTranslate, btnChipCode, btnChipWorkNote)
    }

    private val messages = mutableListOf<ChatMessage>()
    private val profiles = mutableListOf<AiProfile>()
    private val models = mutableListOf<String>()
    private val reasoningByMessageId = mutableMapOf<String, String>()
    private val expandedThinkingIds = mutableSetOf<String>()
    private val formattedMessageCache = mutableMapOf<String, CachedAssistantMessage>()

    private lateinit var chatAdapter: ChatAdapter
    private var suppressProfileCallback = false
    private var suppressModelCallback = false

    private var activeStreamCall: Call? = null
    private var activeModelsJob: Job? = null
    private var streamParseJob: Job? = null
    private var streamGeneration = 0L
    private var streamingFlag = false
    private var streamingAssistantIndex = -1
    private val streamingBuffer = StringBuilder()
    private val streamingReasoningBuffer = StringBuilder()
    private var visualProfile: VisualProfile = prefs.visualProfile
    private var pendingStreamFlush = false
    private var autoScrollPaused = false

    private var isNightMode = false
    private var isTabVisible = false
    private var detailOpen = false
    private var hermesMode = prefs.aiSubMode != "native"
    private var hermesWebView: WebView? = null
    private var loadedHermesUrl = ""
    private var pendingMicAfterPermission = false

    private var speechRecognizer: SpeechRecognizer? = null
    private var isListening = false
    private var micBaseDraft = ""

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var ttsInitAttempted = false

    private val timeFormat = SimpleDateFormat("HH:mm", Locale("tr", "TR"))

    private data class MarkdownColors(
        val codeBg: Int,
        val codeText: Int,
        val boldColor: Int
    )

    private data class ParsedStreamPayload(
        val split: SplitAiContent,
        val visibleAnswer: String,
        val parsedSpans: Pair<String, List<FormatSpan>>
    )

    private data class CachedAssistantMessage(
        val rawContent: String,
        val extraReasoning: String,
        val isStreaming: Boolean,
        val split: SplitAiContent,
        val visibleAnswer: String,
        val formattedAnswer: CharSequence
    )

    private val flushStreamRunnable = Runnable {
        pendingStreamFlush = false
        if (!streamingFlag) return@Runnable
        if (streamParseJob?.isActive == true) {
            // Aktif arka plan ayrıştırması bitince yeni gelen parçalar için tekrar planlanacak.
            return@Runnable
        }
        val idx = streamingAssistantIndex
        if (idx !in messages.indices) return@Runnable

        val msgId = messages[idx].id
        val rawSnapshot = streamingBuffer.toString()
        val reasoningSnapshot = streamingReasoningBuffer.toString()
        val generation = streamGeneration

        streamParseJob = scope.launch {
            val parsed = withContext(Dispatchers.Default) {
                val split = AiMessageFormatter.splitThinkingAndAnswer(
                    rawContent = rawSnapshot,
                    extraReasoning = reasoningSnapshot,
                    isStreaming = true
                )
                val visibleAnswer = resolveVisibleAnswer(split)
                val parsedSpans = AiMessageFormatter.parseMarkdownForSpans(visibleAnswer)
                ParsedStreamPayload(
                    split = split,
                    visibleAnswer = visibleAnswer,
                    parsedSpans = parsedSpans
                )
            }

            if (generation != streamGeneration || !streamingFlag) return@launch
            if (idx !in messages.indices || messages[idx].id != msgId) return@launch

            messages[idx] = messages[idx].copy(content = rawSnapshot)
            val effectiveReasoning = if (reasoningSnapshot.isNotBlank()) {
                reasoningByMessageId[msgId] = reasoningSnapshot
                reasoningSnapshot
            } else {
                reasoningByMessageId[msgId].orEmpty()
            }

            val colors = resolveMarkdownColors()
            val formattedAnswer = AiMessageFormatter.buildFormattedMarkdown(
                parsed = parsed.parsedSpans,
                codeBgColor = colors.codeBg,
                codeTextColor = colors.codeText,
                boldColor = colors.boldColor
            )
            formattedMessageCache[msgId] = CachedAssistantMessage(
                rawContent = rawSnapshot,
                extraReasoning = effectiveReasoning,
                isStreaming = true,
                split = parsed.split,
                visibleAnswer = parsed.visibleAnswer,
                formattedAnswer = formattedAnswer
            )

            chatAdapter.notifyItemChanged(idx, PAYLOAD_STREAM_TEXT)
            if (!autoScrollPaused) {
                scrollToBottom()
            } else {
                btnJumpBottom.visibility = View.VISIBLE
            }

            if (streamingBuffer.length != rawSnapshot.length ||
                streamingReasoningBuffer.length != reasoningSnapshot.length
            ) {
                scheduleStreamFlush()
            }
        }
    }

    init {
        setupHub(rootView)
        setupHermesControls()
        setupRecycler()
        setupControls()
        loadChatHistory()
        reloadProfiles(fetchModelsAfter = false)
        setHermesMode(hermesMode, save = false)
        updateTtsToggleUi()
        updateSendStopUi()
        applyTheme(ThemeRes)
    }

    // ------------------------------------------------------------ Public API

    fun isStreaming(): Boolean = streamingFlag

    fun applyVisualProfile(profile: VisualProfile) {
        visualProfile = profile
    }

    fun handleBackPressed(): Boolean {
        if (!detailOpen) return false
        val wv = hermesWebView
        if (hermesMode && wv != null && wv.canGoBack()) {
            hideHermesError()
            wv.goBack()
        } else {
            showHub()
        }
        return true
    }

    fun onHermesUrlChanged() {
        val target = currentHermesUrl()
        hermesUrlChip.text = target
        if (isTabVisible && detailOpen && hermesMode && target != loadedHermesUrl) {
            destroyHermesWebView()
            ensureHermesWebView()
        }
    }

    fun onTabShown() {
        isTabVisible = true
        if (!detailOpen) {
            agentsPane.start()
            return
        }
        agentsPane.stop()
        if (hermesMode) {
            ensureHermesWebView()
            return
        }
        if (models.isEmpty()) {
            refreshModels()
        }
        if (prefs.aiTtsEnabled) {
            ensureTtsInitialized()
        }
        if (!autoScrollPaused) {
            scrollToBottom()
        }
    }

    fun onTabHidden() {
        isTabVisible = false
        showHub()
        agentsPane.stop()
    }

    fun onStop() {
        destroyHermesWebView()
    }

    fun onProfilesChanged() {
        reloadProfiles(fetchModelsAfter = isTabVisible)
    }

    fun onAudioPermissionResult(granted: Boolean) {
        val shouldStart = pendingMicAfterPermission
        pendingMicAfterPermission = false
        if (granted) {
            if (shouldStart) startListening()
        } else {
            showBanner(context.getString(R.string.ai_mic_permission_denied), isError = true)
        }
    }

    fun applyTheme(themeRes: ThemeRes = ThemeRes) {
        if (isNightMode) {
            applyNightMode(true)
            return
        }
        aiRoot.setBackgroundColor(themeRes.color(context, R.attr.visionBackground))
        hermesContainer.setBackgroundColor(themeRes.color(context, R.attr.visionBackground))
        hermesProgressBar.progressTintList = ColorStateList.valueOf(themeRes.color(context, R.attr.visionAccent))
        topControlsScroll.background = themeRes.drawable(context, R.attr.visionCardDrawable)
        inputBar.background = themeRes.drawable(context, R.attr.visionCardDrawable)
        profileSpinner.background = themeRes.drawable(context, R.attr.visionInputDrawable)
        modelSpinner.background = themeRes.drawable(context, R.attr.visionInputDrawable)
        inputEdit.background = themeRes.drawable(context, R.attr.visionInputDrawable)

        val textPrimary = themeRes.color(context, R.attr.visionTextPrimary)
        val textMuted = themeRes.color(context, R.attr.visionTextMuted)
        val textSecondary = themeRes.color(context, R.attr.visionTextSecondary)
        val danger = themeRes.color(context, R.attr.visionDanger)
        val warning = themeRes.color(context, R.attr.visionWarning)
        tintHub(textPrimary, textMuted)

        hermesUrlChip.background = themeRes.drawable(context, R.attr.visionBadgeNeutralDrawable)
        hermesUrlChip.setTextColor(textSecondary)
        btnHermesBack.background = themeRes.drawable(context, R.attr.visionButtonDrawable)
        btnHermesBack.imageTintList = ColorStateList.valueOf(textPrimary)
        btnHermesReload.background = themeRes.drawable(context, R.attr.visionButtonDrawable)
        btnHermesReload.imageTintList = ColorStateList.valueOf(textPrimary)
        hermesErrorOverlay.setBackgroundColor(themeRes.color(context, R.attr.visionBackground))
        hermesErrorIcon.imageTintList = ColorStateList.valueOf(warning)
        hermesErrorTitle.setTextColor(textPrimary)
        hermesErrorSubtitle.setTextColor(textSecondary)
        hermesErrorDetail.setTextColor(textMuted)
        btnHermesRetry.background = themeRes.drawable(context, R.attr.visionPrimaryButtonDrawable)
        btnHermesRetry.setTextColor(themeRes.color(context, R.attr.visionPrimaryButtonTextColor))
        btnHermesChangeUrl.background = themeRes.drawable(context, R.attr.visionButtonDrawable)
        btnHermesChangeUrl.setTextColor(textPrimary)
        updateModePillsUi(themeRes)
        hermesWebView?.let { injectHermesColorScheme(it) }

        emptyTitle.setTextColor(textPrimary)
        emptySubtitle.setTextColor(textMuted)
        inputEdit.setTextColor(textPrimary)
        inputEdit.setHintTextColor(textMuted)

        btnRefreshModels.background = themeRes.drawable(context, R.attr.visionButtonDrawable)
        btnRefreshModels.imageTintList = ColorStateList.valueOf(textPrimary)

        btnCopyAll.background = themeRes.drawable(context, R.attr.visionButtonDrawable)
        btnCopyAll.setTextColor(textSecondary)

        btnNewChat.background = themeRes.drawable(context, R.attr.visionButtonDrawable)
        btnNewChat.setTextColor(textPrimary)

        btnJumpBottom.background = themeRes.drawable(context, R.attr.visionPillActiveDrawable)
        btnJumpBottom.setTextColor(themeRes.color(context, R.attr.visionPillActiveTextColor))

        for (chip in quickChips) {
            chip.background = themeRes.drawable(context, R.attr.visionPillInactiveDrawable)
            chip.setTextColor(textSecondary)
        }

        btnMic.background = if (isListening) {
            themeRes.drawable(context, R.attr.visionDangerButtonDrawable)
        } else {
            themeRes.drawable(context, R.attr.visionMicDrawable)
        }
        btnMic.imageTintList = ColorStateList.valueOf(if (isListening) danger else textPrimary)

        statusBanner.background = themeRes.drawable(context, R.attr.visionCardAltDrawable)
        statusBanner.setTextColor(themeRes.color(context, R.attr.visionWarning))

        updateTtsToggleUi()
        updateSendStopUi()

        if (themeRes.bool(context, R.attr.visionIsMonospace)) {
            applyMonospaceRecursive(aiRoot)
        }

        profileSpinner.adapter?.let { (it as? ArrayAdapter<*>)?.notifyDataSetChanged() }
        modelSpinner.adapter?.let { (it as? ArrayAdapter<*>)?.notifyDataSetChanged() }
        formattedMessageCache.clear()
        chatAdapter.notifyDataSetChanged()
    }

    fun applyNightMode(enabled: Boolean) {
        isNightMode = enabled
        if (!enabled) {
            applyTheme(ThemeRes)
            return
        }

        val black = ContextCompat.getColor(context, R.color.night_root_black)
        val amberPrimary = ContextCompat.getColor(context, R.color.night_amber_primary)
        val amberSecondary = ContextCompat.getColor(context, R.color.night_amber_secondary)
        val amberMuted = ContextCompat.getColor(context, R.color.night_amber_muted)

        aiRoot.setBackgroundColor(black)
        tintHub(amberPrimary, amberMuted)
        hermesContainer.setBackgroundColor(black)
        hermesUrlChip.background = ContextCompat.getDrawable(context, R.drawable.bg_night_flat)
        hermesUrlChip.setTextColor(amberSecondary)
        btnHermesBack.background = ContextCompat.getDrawable(context, R.drawable.bg_night_flat)
        btnHermesBack.imageTintList = ColorStateList.valueOf(amberSecondary)
        btnHermesReload.background = ContextCompat.getDrawable(context, R.drawable.bg_night_flat)
        btnHermesReload.imageTintList = ColorStateList.valueOf(amberSecondary)
        hermesErrorOverlay.setBackgroundColor(black)
        hermesErrorIcon.imageTintList = ColorStateList.valueOf(amberPrimary)
        hermesErrorTitle.setTextColor(amberPrimary)
        hermesErrorSubtitle.setTextColor(amberSecondary)
        hermesErrorDetail.setTextColor(amberMuted)
        btnHermesRetry.background = ContextCompat.getDrawable(context, R.drawable.bg_night_line_strong)
        btnHermesRetry.setTextColor(amberPrimary)
        btnHermesChangeUrl.background = ContextCompat.getDrawable(context, R.drawable.bg_night_flat)
        btnHermesChangeUrl.setTextColor(amberSecondary)
        updateModePillsUi(ThemeRes)
        hermesWebView?.let { injectHermesColorScheme(it) }
        topControlsScroll.background = ContextCompat.getDrawable(context, R.drawable.bg_night_flat)
        inputBar.background = ContextCompat.getDrawable(context, R.drawable.bg_night_flat)
        profileSpinner.background = ContextCompat.getDrawable(context, R.drawable.bg_night_flat)
        modelSpinner.background = ContextCompat.getDrawable(context, R.drawable.bg_night_flat)
        inputEdit.background = ContextCompat.getDrawable(context, R.drawable.bg_night_line)
        statusBanner.background = ContextCompat.getDrawable(context, R.drawable.bg_night_flat)
        statusBanner.setTextColor(amberPrimary)

        emptyTitle.setTextColor(amberPrimary)
        emptySubtitle.setTextColor(amberMuted)
        inputEdit.setTextColor(amberPrimary)
        inputEdit.setHintTextColor(amberMuted)

        btnRefreshModels.background = ContextCompat.getDrawable(context, R.drawable.bg_night_flat)
        btnRefreshModels.imageTintList = ColorStateList.valueOf(amberSecondary)

        btnCopyAll.background = ContextCompat.getDrawable(context, R.drawable.bg_night_flat)
        btnCopyAll.setTextColor(amberMuted)

        btnNewChat.background = ContextCompat.getDrawable(context, R.drawable.bg_night_flat)
        btnNewChat.setTextColor(amberSecondary)

        btnJumpBottom.background = ContextCompat.getDrawable(context, R.drawable.bg_night_line_strong)
        btnJumpBottom.setTextColor(amberPrimary)

        for (chip in quickChips) {
            chip.background = ContextCompat.getDrawable(context, R.drawable.bg_night_flat)
            chip.setTextColor(amberSecondary)
        }

        btnMic.background = ContextCompat.getDrawable(context, if (isListening) R.drawable.bg_night_ring else R.drawable.bg_night_ring_muted)
        btnMic.imageTintList = ColorStateList.valueOf(if (isListening) amberPrimary else amberSecondary)

        btnTtsToggle.background = ContextCompat.getDrawable(context, if (prefs.aiTtsEnabled) R.drawable.bg_night_line_strong else R.drawable.bg_night_flat)
        btnTtsToggle.setTextColor(if (prefs.aiTtsEnabled) amberPrimary else amberMuted)

        btnSendOrStop.background = ContextCompat.getDrawable(context, R.drawable.bg_night_ring)
        btnSendOrStop.imageTintList = ColorStateList.valueOf(amberPrimary)
        btnSendOrStop.setImageResource(if (streamingFlag) R.drawable.ic_stop else R.drawable.ic_send)

        profileSpinner.adapter?.let { (it as? ArrayAdapter<*>)?.notifyDataSetChanged() }
        modelSpinner.adapter?.let { (it as? ArrayAdapter<*>)?.notifyDataSetChanged() }
        formattedMessageCache.clear()
        chatAdapter.notifyDataSetChanged()
    }

    fun onAgentsChanged() = agentsPane.render()

    fun release() {
        agentsPane.stop()
        destroyHermesWebView()
        stopStream(showStoppedMessage = false)
        cancelStreamParse()
        formattedMessageCache.clear()
        activeModelsJob?.cancel()
        mainHandler.removeCallbacksAndMessages(null)
        pendingStreamFlush = false
        stopListening(clearBanner = false)
        destroySpeechRecognizer()
        stopSpeaking()
        tts?.shutdown()
        tts = null
        ttsReady = false
        scope.cancel()
    }

    // ------------------------------------------------------------- Giriş ekranı

    private fun setupHub(root: View) {
        root.findViewById<View>(R.id.btnAiHubHomelab).setOnClickListener { openHomelab() }
        root.findViewById<View>(R.id.btnAiHubClaude).setOnClickListener { openApp(CLAUDE_PACKAGE) }
        root.findViewById<View>(R.id.btnAiHubAntigravity).setOnClickListener { openApp(ANTIGRAVITY_PACKAGE) }
        btnHubBack.setOnClickListener { showHub() }
    }

    private fun openHomelab() {
        detailOpen = true
        hub.visibility = View.GONE
        content.visibility = View.VISIBLE
        onTabShown()
    }

    private fun showHub() {
        detailOpen = false
        stopSpeaking()
        stopListening(clearBanner = true)
        destroyHermesWebView()
        content.visibility = View.GONE
        hub.visibility = View.VISIBLE
        if (isTabVisible) agentsPane.start()
    }

    /** Uygulama kuruluysa açar, değilse Play Store sayfasına götürür. */
    private fun openApp(packageName: String) {
        val intent = context.packageManager.getLaunchIntentForPackage(packageName)
            ?: Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$packageName"))
        try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(context, R.string.ai_hub_app_missing, Toast.LENGTH_SHORT).show()
        }
    }

    /** Tema ve gece modunda giriş ekranının yazı, simge ve çizgi renkleri. */
    private fun tintHub(primary: Int, muted: Int) {
        btnHubBack.imageTintList = ColorStateList.valueOf(primary)
        agentsPane.tint(primary, muted)
        for (i in 0 until hubIcons.childCount) {
            val child = hubIcons.getChildAt(i)
            if (child !is ViewGroup) {
                child.setBackgroundColor(muted)
                continue
            }
            (child.getChildAt(0) as ImageView).imageTintList = ColorStateList.valueOf(primary)
            (child.getChildAt(1) as TextView).setTextColor(primary)
            (child.getChildAt(2) as TextView).setTextColor(muted)
        }
    }

    // ------------------------------------------------------------- Hermes WebView

    private fun currentHermesUrl(): String =
        prefs.hermesWebUrl.trim().ifEmpty { VisionPrefs.DEFAULT_HERMES_WEB_URL }

    private fun setupHermesControls() {
        hermesUrlChip.text = currentHermesUrl()
        btnModeHermes.setOnClickListener { setHermesMode(true, save = true) }
        btnModeNative.setOnClickListener { setHermesMode(false, save = true) }
        hermesUrlChip.setOnClickListener { showEditHermesUrlDialog() }
        btnHermesChangeUrl.setOnClickListener { showEditHermesUrlDialog() }
        btnHermesBack.setOnClickListener {
            val wv = hermesWebView ?: return@setOnClickListener
            if (wv.canGoBack()) {
                hideHermesError()
                wv.goBack()
            }
        }
        btnHermesReload.setOnClickListener { reloadHermesWebView() }
        btnHermesRetry.setOnClickListener { reloadHermesWebView() }
    }

    private fun setHermesMode(enabled: Boolean, save: Boolean) {
        hermesMode = enabled
        if (save) {
            prefs.aiSubMode = if (enabled) "hermes" else "native"
        }
        hermesContainer.visibility = if (enabled) View.VISIBLE else View.GONE
        hermesControls.visibility = if (enabled) View.VISIBLE else View.GONE
        nativeContainer.visibility = if (enabled) View.GONE else View.VISIBLE
        updateModePillsUi(ThemeRes)

        if (enabled) {
            stopSpeaking()
            stopListening(clearBanner = true)
            if (isTabVisible) {
                ensureHermesWebView()
            }
        } else {
            destroyHermesWebView()
            if (isTabVisible && models.isEmpty()) {
                refreshModels()
            }
            if (isTabVisible && prefs.aiTtsEnabled) {
                ensureTtsInitialized()
            }
        }
    }

    private fun updateModePillsUi(themeRes: ThemeRes) {
        if (isNightMode) {
            val black = ContextCompat.getColor(context, R.color.night_root_black)
            val amberPrimary = ContextCompat.getColor(context, R.color.night_amber_primary)
            val amberMuted = ContextCompat.getColor(context, R.color.night_amber_muted)
            btnModeHermes.background = ContextCompat.getDrawable(context, R.drawable.bg_night_line_strong).takeIf { hermesMode }
            btnModeHermes.setTextColor(if (hermesMode) amberPrimary else amberMuted)
            btnModeNative.background = ContextCompat.getDrawable(context, R.drawable.bg_night_line_strong).takeIf { !hermesMode }
            btnModeNative.setTextColor(if (!hermesMode) amberPrimary else amberMuted)
            return
        }
        val activeBg = themeRes.drawable(context, R.attr.visionPillActiveDrawable)
        val inactiveBg = themeRes.drawable(context, R.attr.visionPillInactiveDrawable)
        val activeText = themeRes.color(context, R.attr.visionPillActiveTextColor)
        val inactiveText = themeRes.color(context, R.attr.visionTextSecondary)
        btnModeHermes.background = if (hermesMode) activeBg else inactiveBg
        btnModeHermes.setTextColor(if (hermesMode) activeText else inactiveText)
        btnModeNative.background = if (!hermesMode) activeBg else inactiveBg
        btnModeNative.setTextColor(if (!hermesMode) activeText else inactiveText)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun ensureHermesWebView() {
        val url = currentHermesUrl()
        hermesUrlChip.text = url
        if (!AppShortcutsRegistry.isAllowedUrl(url)) {
            showHermesError(context.getString(R.string.ai_hermes_invalid_url))
            return
        }
        val existing = hermesWebView
        if (existing != null) {
            if (loadedHermesUrl != url) {
                hideHermesError()
                loadedHermesUrl = url
                existing.loadUrl(url)
            }
            return
        }
        hideHermesError()
        loadedHermesUrl = url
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
                    val target = request?.url?.toString().orEmpty()
                    return !AppShortcutsRegistry.isAllowedUrl(target)
                }

                override fun onPageFinished(view: WebView?, pageUrl: String?) {
                    btnHermesBack.alpha = if (view?.canGoBack() == true) 1.0f else 0.45f
                    if (view != null) {
                        injectHermesColorScheme(view)
                    }
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?
                ) {
                    if (request?.isForMainFrame == true) {
                        showHermesError(error?.description?.toString().orEmpty())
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
                            showHermesError("HTTP $code")
                        }
                    }
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    if (newProgress in 1..99) {
                        hermesProgressBar.visibility = View.VISIBLE
                        hermesProgressBar.progress = newProgress
                    } else {
                        hermesProgressBar.visibility = View.GONE
                    }
                }
            }
        }
        try {
            val cm = CookieManager.getInstance()
            cm.setAcceptCookie(true)
            cm.setAcceptThirdPartyCookies(wv, true)
        } catch (_: Throwable) {
        }
        hermesWebView = wv
        btnHermesBack.alpha = 0.45f
        hermesProgressBar.progress = 0
        hermesProgressBar.visibility = View.VISIBLE
        hermesWebHost.removeAllViews()
        hermesWebHost.addView(wv)
        wv.loadUrl(url)
    }

    private fun reloadHermesWebView() {
        val url = currentHermesUrl()
        if (!AppShortcutsRegistry.isAllowedUrl(url)) {
            showHermesError(context.getString(R.string.ai_hermes_invalid_url))
            return
        }
        hideHermesError()
        val wv = hermesWebView
        if (wv == null) {
            ensureHermesWebView()
            return
        }
        if (wv.url.isNullOrBlank() || wv.url == "about:blank" || loadedHermesUrl != url) {
            loadedHermesUrl = url
            wv.loadUrl(url)
        } else {
            wv.reload()
        }
    }

    private fun destroyHermesWebView() {
        hideHermesError()
        loadedHermesUrl = ""
        val wv = hermesWebView
        hermesWebView = null
        if (wv != null) {
            try {
                wv.stopLoading()
                wv.loadUrl("about:blank")
                wv.clearHistory()
            } catch (_: Throwable) {
            }
            hermesWebHost.removeAllViews()
            try {
                wv.destroy()
            } catch (_: Throwable) {
            }
        } else {
            hermesWebHost.removeAllViews()
        }
        hermesProgressBar.visibility = View.GONE
    }

    private fun showHermesError(detail: String) {
        hermesProgressBar.visibility = View.GONE
        if (detail.isNotBlank()) {
            hermesErrorDetail.text = detail
            hermesErrorDetail.visibility = View.VISIBLE
        } else {
            hermesErrorDetail.visibility = View.GONE
        }
        hermesErrorOverlay.visibility = View.VISIBLE
    }

    private fun hideHermesError() {
        hermesErrorOverlay.visibility = View.GONE
        hermesErrorDetail.text = ""
    }

    private fun injectHermesColorScheme(wv: WebView) {
        val js = if (isNightMode) {
            "(function(){try{var d=document.documentElement;d.style.colorScheme='dark';if(!document.getElementById('__vision_night')){var s=document.createElement('style');s.id='__vision_night';s.textContent='html,body{background:#000!important;color-scheme:dark!important;}';document.head.appendChild(s);}}catch(e){}})();"
        } else {
            "(function(){try{var s=document.getElementById('__vision_night');if(s)s.remove();document.documentElement.style.colorScheme='';}catch(e){}})();"
        }
        try {
            wv.evaluateJavascript(js, null)
        } catch (_: Throwable) {
        }
    }

    private fun showEditHermesUrlDialog() {
        val edit = EditText(context).apply {
            setText(currentHermesUrl())
            hint = context.getString(R.string.ai_hermes_edit_url_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine(true)
            minHeight = (48 * context.resources.displayMetrics.density).toInt()
            setPadding(24, 16, 24, 16)
        }
        AlertDialog.Builder(context, ThemeRes.resId(context, R.attr.visionDialogTheme))
            .setTitle(R.string.ai_hermes_edit_url_title)
            .setView(edit)
            .setPositiveButton(R.string.apps_add_shortcut_save) { _, _ ->
                val raw = edit.text?.toString()?.trim().orEmpty()
                if (!AppShortcutsRegistry.isAllowedUrl(raw)) {
                    Toast.makeText(context, R.string.ai_hermes_invalid_url, Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                prefs.hermesWebUrl = raw
                hermesUrlChip.text = raw
                destroyHermesWebView()
                if (isTabVisible && hermesMode) {
                    ensureHermesWebView()
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    // ------------------------------------------------------------- Setup UI

    private fun setupRecycler() {
        chatAdapter = ChatAdapter()
        chatList.layoutManager = LinearLayoutManager(context).apply {
            stackFromEnd = true
        }
        chatList.adapter = chatAdapter
        chatList.itemAnimator = null // akış sırasında yanıp sönmeyi önler

        chatList.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                val canScrollDown = recyclerView.canScrollVertically(1)
                autoScrollPaused = canScrollDown
                btnJumpBottom.visibility = if (canScrollDown && messages.isNotEmpty()) {
                    View.VISIBLE
                } else {
                    View.GONE
                }
            }
        })
    }

    private fun setupControls() {
        btnRefreshModels.setOnClickListener {
            refreshModels()
        }

        btnTtsToggle.setOnClickListener {
            val next = !prefs.aiTtsEnabled
            prefs.aiTtsEnabled = next
            if (next) {
                ensureTtsInitialized()
            } else {
                stopSpeaking()
            }
            updateTtsToggleUi()
        }

        btnCopyAll.setOnClickListener {
            copyWholeConversation()
        }

        btnNewChat.setOnClickListener {
            stopStream(showStoppedMessage = false)
            cancelStreamParse()
            stopSpeaking()
            chatStore.clear()
            messages.clear()
            reasoningByMessageId.clear()
            expandedThinkingIds.clear()
            formattedMessageCache.clear()
            streamingAssistantIndex = -1
            autoScrollPaused = false
            btnJumpBottom.visibility = View.GONE
            chatAdapter.notifyDataSetChanged()
            updateEmptyState()
            hideBanner()
        }

        btnJumpBottom.setOnClickListener {
            autoScrollPaused = false
            btnJumpBottom.visibility = View.GONE
            scrollToBottom()
        }

        btnChipSummarize.setOnClickListener { applyQuickPrompt(R.string.ai_prompt_summarize) }
        btnChipTranslate.setOnClickListener { applyQuickPrompt(R.string.ai_prompt_translate) }
        btnChipCode.setOnClickListener { applyQuickPrompt(R.string.ai_prompt_code) }
        btnChipWorkNote.setOnClickListener { applyQuickPrompt(R.string.ai_prompt_work_note) }

        btnMic.setOnClickListener {
            if (isListening) {
                stopListening(clearBanner = true)
            } else {
                requestAndStartPtt()
            }
        }

        btnSendOrStop.setOnClickListener {
            if (streamingFlag) {
                stopStream(showStoppedMessage = true)
            } else {
                sendCurrentInput()
            }
        }

        inputEdit.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND && !streamingFlag) {
                sendCurrentInput()
                true
            } else {
                false
            }
        }

        profileSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (suppressProfileCallback) return
                val selected = profiles.getOrNull(position) ?: return
                if (selected.id != prefs.activeAiProfileId) {
                    profileStore.setActiveProfile(selected.id)
                    refreshModels()
                }
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }

        modelSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (suppressModelCallback) return
                val selectedModel = models.getOrNull(position) ?: return
                val active = profileStore.getActiveProfile()
                if (active.defaultModel != selectedModel) {
                    profileStore.saveProfile(active.copy(defaultModel = selectedModel))
                    val idx = profiles.indexOfFirst { it.id == active.id }
                    if (idx >= 0) profiles[idx] = active.copy(defaultModel = selectedModel)
                }
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
    }

    private fun applyQuickPrompt(promptRes: Int) {
        val prefix = context.getString(promptRes)
        val existing = inputEdit.text?.toString().orEmpty().trim()
        val combined = if (existing.isEmpty()) prefix else "$prefix$existing"
        inputEdit.setText(combined)
        inputEdit.setSelection(combined.length)
        inputEdit.requestFocus()
    }

    // --------------------------------------------------- Profiles & Models

    private fun reloadProfiles(fetchModelsAfter: Boolean) {
        profiles.clear()
        profiles.addAll(profileStore.listProfiles())
        val active = profileStore.getActiveProfile()
        val names = profiles.map { it.name }

        suppressProfileCallback = true
        profileSpinner.adapter = themedSpinnerAdapter(names)
        val activeIdx = profiles.indexOfFirst { it.id == active.id }.coerceAtLeast(0)
        profileSpinner.setSelection(activeIdx, false)
        suppressProfileCallback = false

        if (active.defaultModel.isNotBlank() && models.isEmpty()) {
            setModelsList(listOf(active.defaultModel), active.defaultModel)
        }
        if (fetchModelsAfter) {
            refreshModels()
        }
    }

    private fun refreshModels() {
        val profile = profileStore.getActiveProfile()
        activeModelsJob?.cancel()
        showBanner(context.getString(R.string.ai_models_loading), isError = false)
        activeModelsJob = scope.launch {
            when (val res = chatClient.fetchModels(profile)) {
                is ApiResult.Success -> {
                    val preferred = profile.defaultModel.takeIf { it in res.data } ?: res.data.first()
                    setModelsList(res.data, preferred)
                    if (profile.defaultModel.isBlank()) {
                        profileStore.saveProfile(profile.copy(defaultModel = preferred))
                    }
                    hideBanner()
                }
                is ApiResult.Error -> {
                    if (profile.defaultModel.isNotBlank()) {
                        setModelsList(listOf(profile.defaultModel), profile.defaultModel)
                    } else {
                        setModelsList(emptyList(), "")
                    }
                    showBanner(res.message, isError = true)
                }
                is ApiResult.Offline -> {
                    if (profile.defaultModel.isNotBlank()) {
                        setModelsList(listOf(profile.defaultModel), profile.defaultModel)
                    } else {
                        setModelsList(emptyList(), "")
                    }
                    showBanner(res.reason, isError = true)
                }
            }
        }
    }

    private fun setModelsList(list: List<String>, selected: String) {
        models.clear()
        models.addAll(list)
        val display = if (list.isEmpty()) {
            listOf(context.getString(R.string.ai_models_empty))
        } else {
            list
        }
        suppressModelCallback = true
        modelSpinner.adapter = themedSpinnerAdapter(display)
        if (list.isNotEmpty()) {
            val idx = list.indexOf(selected).coerceAtLeast(0)
            modelSpinner.setSelection(idx, false)
        }
        suppressModelCallback = false
    }

    private fun currentSelectedModel(): String {
        val pos = modelSpinner.selectedItemPosition
        if (pos in models.indices) return models[pos]
        return profileStore.getActiveProfile().defaultModel
    }

    private fun themedSpinnerAdapter(items: List<String>): ArrayAdapter<String> {
        return object : ArrayAdapter<String>(context, R.layout.item_spinner, items) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val tv = super.getView(position, convertView, parent) as TextView
                val color = if (isNightMode) {
                    ContextCompat.getColor(context, R.color.night_amber_primary)
                } else {
                    ThemeRes.color(context, R.attr.visionTextPrimary)
                }
                tv.setTextColor(color)
                tv.textSize = 13f
                return tv
            }

            override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View {
                val tv = LayoutInflater.from(context)
                    .inflate(R.layout.item_spinner_dropdown, parent, false) as TextView
                tv.text = getItem(position)
                if (isNightMode) {
                    tv.setBackgroundColor(ContextCompat.getColor(context, R.color.night_root_black))
                    tv.setTextColor(ContextCompat.getColor(context, R.color.night_amber_primary))
                } else {
                    tv.setBackgroundColor(ThemeRes.color(context, R.attr.visionSurface))
                    tv.setTextColor(ThemeRes.color(context, R.attr.visionTextPrimary))
                }
                return tv
            }
        }
    }

    // --------------------------------------------------- Chat & Streaming

    private fun loadChatHistory() {
        messages.clear()
        formattedMessageCache.clear()
        messages.addAll(chatStore.load())
        chatAdapter.notifyDataSetChanged()
        updateEmptyState()
        scrollToBottom()
    }

    private fun sendCurrentInput() {
        val prompt = inputEdit.text?.toString()?.trim().orEmpty()
        if (prompt.isEmpty()) return

        stopSpeaking()
        stopListening(clearBanner = false)

        val profile = profileStore.getActiveProfile()
        val model = currentSelectedModel().trim()
        if (model.isBlank()) {
            showBanner(context.getString(R.string.ai_no_model_selected), isError = true)
            return
        }

        hideBanner()
        inputEdit.setText("")

        val insertStart = messages.size
        val userMsg = ChatMessage(
            id = "u-${UUID.randomUUID()}",
            role = "user",
            content = prompt,
            timestampMs = System.currentTimeMillis(),
            model = ""
        )
        messages.add(userMsg)
        val contextSnapshot = messages.toList()

        val assistantMsg = ChatMessage(
            id = "a-${UUID.randomUUID()}",
            role = "assistant",
            content = "",
            timestampMs = System.currentTimeMillis(),
            model = model
        )
        messages.add(assistantMsg)
        cancelStreamParse()
        streamingAssistantIndex = messages.lastIndex
        streamingBuffer.setLength(0)
        streamingReasoningBuffer.setLength(0)
        pendingStreamFlush = false
        autoScrollPaused = false
        btnJumpBottom.visibility = View.GONE

        streamingFlag = true
        updateSendStopUi()
        updateEmptyState()
        chatAdapter.notifyItemRangeInserted(insertStart, 2)
        scrollToBottom()

        activeStreamCall = chatClient.streamChat(
            profile = profile,
            model = model,
            messages = contextSnapshot,
            onDelta = { delta ->
                mainHandler.post {
                    if (!streamingFlag) return@post
                    streamingBuffer.append(delta)
                    scheduleStreamFlush()
                }
            },
            onReasoningDelta = { reasoning ->
                mainHandler.post {
                    if (!streamingFlag) return@post
                    streamingReasoningBuffer.append(reasoning)
                    scheduleStreamFlush()
                }
            },
            onDone = {
                mainHandler.post {
                    finishStreaming(completedNormally = true, errorMessage = null)
                }
            },
            onError = { err ->
                mainHandler.post {
                    finishStreaming(completedNormally = false, errorMessage = err)
                }
            }
        )
    }

    private fun cancelStreamParse() {
        streamGeneration++
        streamParseJob?.cancel()
        streamParseJob = null
    }

    private fun resolveMarkdownColors(): MarkdownColors {
        val black = ContextCompat.getColor(context, R.color.night_root_black)
        val amberPrimary = ContextCompat.getColor(context, R.color.night_amber_primary)
        val amberSecondary = ContextCompat.getColor(context, R.color.night_amber_secondary)
        return MarkdownColors(
            codeBg = if (isNightMode) black else ThemeRes.color(context, R.attr.visionSurfaceAlt),
            codeText = if (isNightMode) amberSecondary else ThemeRes.color(context, R.attr.visionAccent),
            boldColor = if (isNightMode) amberPrimary else ThemeRes.color(context, R.attr.visionTextPrimary)
        )
    }

    private fun resolveVisibleAnswer(split: SplitAiContent): String {
        val hasThinking = split.thinkingText.isNotEmpty()
        return split.answerText.ifEmpty {
            if (split.isThinkingInProgress) "…" else if (hasThinking) "" else "…"
        }
    }

    private fun scheduleStreamFlush() {
        if (pendingStreamFlush) return
        pendingStreamFlush = true
        val delayMs = if (visualProfile == VisualProfile.RICH) RICH_FLUSH_MS else BALANCED_FLUSH_MS
        mainHandler.postDelayed(flushStreamRunnable, delayMs)
    }

    private fun stopStream(showStoppedMessage: Boolean) {
        val call = activeStreamCall
        activeStreamCall = null
        if (call != null) {
            call.cancel()
        }
        cancelStreamParse()
        if (streamingFlag) {
            finishStreaming(completedNormally = false, errorMessage = null)
            if (showStoppedMessage) {
                showBanner(context.getString(R.string.ai_stream_stopped), isError = false)
            }
        }
    }

    private fun finishStreaming(completedNormally: Boolean, errorMessage: String?) {
        mainHandler.removeCallbacks(flushStreamRunnable)
        pendingStreamFlush = false
        cancelStreamParse()
        activeStreamCall = null
        streamingFlag = false
        val idx = streamingAssistantIndex
        streamingAssistantIndex = -1
        updateSendStopUi()

        val rawFinal = streamingBuffer.toString()
        val extraReasoning = streamingReasoningBuffer.toString()
        val split = AiMessageFormatter.splitThinkingAndAnswer(
            rawContent = rawFinal,
            extraReasoning = extraReasoning,
            isStreaming = false
        )

        if (idx in messages.indices) {
            val msgId = messages[idx].id
            if (split.answerText.isEmpty() && split.thinkingText.isEmpty()) {
                messages.removeAt(idx)
                formattedMessageCache.remove(msgId)
                chatAdapter.notifyItemRemoved(idx)
            } else {
                messages[idx] = messages[idx].copy(content = rawFinal)
                if (extraReasoning.isNotBlank()) {
                    reasoningByMessageId[msgId] = extraReasoning.trim()
                }
                formattedMessageCache.remove(msgId)
                chatAdapter.notifyItemChanged(idx)
            }
        }
        chatStore.saveAll(messages)
        updateEmptyState()
        if (!autoScrollPaused) {
            scrollToBottom()
        }

        if (!errorMessage.isNullOrBlank()) {
            showBanner(errorMessage, isError = true)
        } else if (completedNormally && split.answerText.isNotEmpty() && prefs.aiTtsEnabled && isTabVisible) {
            // TTS yalnızca temiz answerText'i okur — <think> / reasoning_content asla okunmaz!
            speak(split.answerText)
        }
    }

    private fun updateSendStopUi() {
        btnSendOrStop.setImageResource(if (streamingFlag) R.drawable.ic_stop else R.drawable.ic_send)
        btnSendOrStop.contentDescription = context.getString(
            if (streamingFlag) R.string.ai_stop_cd else R.string.ai_send_cd
        )
        if (isNightMode) {
            val amberPrimary = ContextCompat.getColor(context, R.color.night_amber_primary)
            val black = ContextCompat.getColor(context, R.color.night_root_black)
            btnSendOrStop.background = ContextCompat.getDrawable(context, R.drawable.bg_night_ring)
            btnSendOrStop.imageTintList = ColorStateList.valueOf(amberPrimary)
            return
        }
        if (streamingFlag) {
            btnSendOrStop.background = ThemeRes.drawable(context, R.attr.visionDangerButtonDrawable)
            btnSendOrStop.imageTintList = ColorStateList.valueOf(
                ThemeRes.color(context, R.attr.visionDanger)
            )
        } else {
            btnSendOrStop.background = ThemeRes.drawable(context, R.attr.visionHeroDrawable)
            btnSendOrStop.imageTintList = ColorStateList.valueOf(
                ThemeRes.color(context, R.attr.visionHeroTint)
            )
        }
    }

    private fun updateEmptyState() {
        val empty = messages.isEmpty()
        emptyState.visibility = if (empty) View.VISIBLE else View.GONE
        chatList.visibility = if (empty) View.GONE else View.VISIBLE
        if (empty) {
            btnJumpBottom.visibility = View.GONE
        }
    }

    private fun scrollToBottom() {
        if (messages.isNotEmpty()) {
            chatList.scrollToPosition(messages.lastIndex)
        }
    }

    private fun copyWholeConversation() {
        if (messages.isEmpty()) {
            Toast.makeText(context, context.getString(R.string.ai_copy_all_empty), Toast.LENGTH_SHORT).show()
            return
        }
        val transcript = messages.joinToString("\n\n") { msg ->
            val isUser = msg.role.equals("user", ignoreCase = true)
            val speaker = context.getString(if (isUser) R.string.ai_role_user else R.string.ai_role_assistant)
            val body = if (isUser) {
                msg.content.trim()
            } else {
                AiMessageFormatter.splitThinkingAndAnswer(
                    rawContent = msg.content,
                    extraReasoning = reasoningByMessageId[msg.id].orEmpty()
                ).answerText.ifEmpty { msg.content.trim() }
            }
            "$speaker: $body"
        }
        copyToClipboard(transcript, toastRes = R.string.ai_copy_all_done)
    }

    // --------------------------------------------------- Push-to-Talk (PTT)

    private fun requestAndStartPtt() {
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            pendingMicAfterPermission = true
            onRequestAudioPermission()
            return
        }
        startListening()
    }

    private fun startListening() {
        stopSpeaking()
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            showBanner(context.getString(R.string.ai_mic_unavailable), isError = true)
            return
        }

        if (speechRecognizer == null) {
            speechRecognizer = SpeechRecognizer.createSpeechRecognizer(context).apply {
                setRecognitionListener(pttListener)
            }
        }

        micBaseDraft = inputEdit.text?.toString()?.trim().orEmpty()
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "tr-TR")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "tr-TR")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }

        try {
            isListening = true
            updateMicUi()
            showBanner(context.getString(R.string.ai_mic_listening), isError = false)
            speechRecognizer?.startListening(intent)
        } catch (e: Exception) {
            isListening = false
            updateMicUi()
            showBanner(
                context.getString(R.string.ai_mic_error_fmt, e.message ?: "başlatılamadı"),
                isError = true
            )
        }
    }

    private fun stopListening(clearBanner: Boolean) {
        if (isListening) {
            try {
                speechRecognizer?.stopListening()
            } catch (_: Exception) {
            }
            isListening = false
            updateMicUi()
        }
        if (clearBanner && statusBanner.text == context.getString(R.string.ai_mic_listening)) {
            hideBanner()
        }
    }

    private fun destroySpeechRecognizer() {
        try {
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
        } catch (_: Exception) {
        }
        speechRecognizer = null
        isListening = false
    }

    private fun updateMicUi() {
        if (isNightMode) {
            val black = ContextCompat.getColor(context, R.color.night_root_black)
            val amberPrimary = ContextCompat.getColor(context, R.color.night_amber_primary)
            val amberSecondary = ContextCompat.getColor(context, R.color.night_amber_secondary)
            val amberMuted = ContextCompat.getColor(context, R.color.night_amber_muted)
            btnMic.background = ContextCompat.getDrawable(context, if (isListening) R.drawable.bg_night_ring else R.drawable.bg_night_ring_muted)
            btnMic.imageTintList = ColorStateList.valueOf(if (isListening) amberPrimary else amberSecondary)
            return
        }
        btnMic.background = if (isListening) {
            ThemeRes.drawable(context, R.attr.visionDangerButtonDrawable)
        } else {
            ThemeRes.drawable(context, R.attr.visionMicDrawable)
        }
        val tint = if (isListening) {
            ThemeRes.color(context, R.attr.visionDanger)
        } else {
            ThemeRes.color(context, R.attr.visionTextPrimary)
        }
        btnMic.imageTintList = ColorStateList.valueOf(tint)
    }

    private val pttListener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) = Unit
        override fun onBeginningOfSpeech() = Unit
        override fun onRmsChanged(rmsdB: Float) = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() {
            mainHandler.post {
                isListening = false
                updateMicUi()
            }
        }

        override fun onError(error: Int) {
            mainHandler.post {
                isListening = false
                updateMicUi()
                val label = when (error) {
                    SpeechRecognizer.ERROR_AUDIO -> "ses kaydı hatası"
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "mikrofon izni eksik"
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "ağ hatası"
                    SpeechRecognizer.ERROR_NO_MATCH -> "anlaşılır konuşma algılanmadı"
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "konuşma zaman aşımı"
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "tanıma servisi meşgul"
                    else -> "kod $error"
                }
                showBanner(context.getString(R.string.ai_mic_error_fmt, label), isError = true)
            }
        }

        override fun onResults(results: Bundle?) {
            val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()?.trim().orEmpty()
            mainHandler.post {
                isListening = false
                updateMicUi()
                if (text.isNotEmpty()) {
                    applyRecognizedText(text)
                    hideBanner()
                }
            }
        }

        override fun onPartialResults(partialResults: Bundle?) {
            val text = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()?.trim().orEmpty()
            if (text.isNotEmpty()) {
                mainHandler.post { applyRecognizedText(text) }
            }
        }

        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    private fun applyRecognizedText(recognized: String) {
        val combined = if (micBaseDraft.isEmpty()) recognized else "$micBaseDraft $recognized"
        inputEdit.setText(combined)
        inputEdit.setSelection(combined.length)
    }

    // --------------------------------------------------- Text-to-Speech

    private fun updateTtsToggleUi() {
        val enabled = prefs.aiTtsEnabled
        btnTtsToggle.text = context.getString(if (enabled) R.string.ai_tts_on else R.string.ai_tts_off)
        if (isNightMode) {
            val black = ContextCompat.getColor(context, R.color.night_root_black)
            val amberPrimary = ContextCompat.getColor(context, R.color.night_amber_primary)
            val amberMuted = ContextCompat.getColor(context, R.color.night_amber_muted)
            btnTtsToggle.background = ContextCompat.getDrawable(context, if (enabled) R.drawable.bg_night_line_strong else R.drawable.bg_night_flat)
            btnTtsToggle.setTextColor(if (enabled) amberPrimary else amberMuted)
            return
        }
        btnTtsToggle.background = ThemeRes.drawable(
            context,
            if (enabled) R.attr.visionPillActiveDrawable else R.attr.visionPillInactiveDrawable
        )
        btnTtsToggle.setTextColor(
            ThemeRes.color(
                context,
                if (enabled) R.attr.visionPillActiveTextColor else R.attr.visionTextSecondary
            )
        )
    }

    private fun ensureTtsInitialized() {
        if (ttsInitAttempted) return
        ttsInitAttempted = true
        try {
            tts = TextToSpeech(context.applicationContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    val trLocale = Locale("tr", "TR")
                    val langResult = tts?.setLanguage(trLocale)
                    ttsReady = langResult != TextToSpeech.LANG_MISSING_DATA &&
                        langResult != TextToSpeech.LANG_NOT_SUPPORTED
                    if (!ttsReady) {
                        mainHandler.post {
                            showBanner(context.getString(R.string.ai_tts_unavailable), isError = false)
                        }
                    }
                } else {
                    ttsReady = false
                }
            }
        } catch (_: Exception) {
            ttsReady = false
        }
    }

    private fun speak(text: String) {
        if (!prefs.aiTtsEnabled) return
        ensureTtsInitialized()
        if (!ttsReady) return
        try {
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "vision-ai-${System.currentTimeMillis()}")
        } catch (_: Exception) {
        }
    }

    private fun stopSpeaking() {
        try {
            tts?.stop()
        } catch (_: Exception) {
        }
    }

    // --------------------------------------------------- Banner & Helpers

    private fun showBanner(message: String, isError: Boolean) {
        statusBanner.text = message
        statusBanner.visibility = View.VISIBLE
        if (isNightMode) {
            statusBanner.setTextColor(
                ContextCompat.getColor(
                    context,
                    if (isError) R.color.night_amber_primary else R.color.night_amber_secondary
                )
            )
        } else {
            statusBanner.setTextColor(
                ThemeRes.color(context, if (isError) R.attr.visionDanger else R.attr.visionWarning)
            )
        }
    }

    private fun hideBanner() {
        statusBanner.visibility = View.GONE
    }

    private fun copyToClipboard(text: String, toastRes: Int = R.string.ai_copied) {
        if (text.isBlank()) return
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText("E.K.S.E.N AI", text))
        Toast.makeText(context, context.getString(toastRes), Toast.LENGTH_SHORT).show()
    }

    private fun maxBubbleTextWidthPx(): Int {
        val dm = context.resources.displayMetrics
        val contentMax = (dm.widthPixels * 0.78f).toInt()
        val minWidth = dp(200f)
        return contentMax.coerceAtLeast(minWidth)
    }

    private fun dp(value: Float): Int = (value * context.resources.displayMetrics.density).toInt()

    private fun applyMonospaceRecursive(view: View) {
        if (view is TextView) view.typeface = Typeface.MONOSPACE
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                applyMonospaceRecursive(view.getChildAt(i))
            }
        }
    }

    // --------------------------------------------------- RecyclerView Adapter

    private inner class ChatAdapter : RecyclerView.Adapter<ChatAdapter.Holder>() {

        inner class Holder(view: View) : RecyclerView.ViewHolder(view) {
            val row: LinearLayout = view.findViewById(R.id.chatItemRow)
            val bubble: LinearLayout = view.findViewById(R.id.chatBubble)
            val roleLabel: TextView = view.findViewById(R.id.chatRoleLabel)
            val modelLabel: TextView = view.findViewById(R.id.chatModelLabel)
            val timeLabel: TextView = view.findViewById(R.id.chatTimeLabel)
            val thinkingToggle: TextView = view.findViewById(R.id.chatThinkingToggle)
            val thinkingText: TextView = view.findViewById(R.id.chatThinkingText)
            val contentText: TextView = view.findViewById(R.id.chatContentText)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_chat_message, parent, false)
            return Holder(view)
        }

        override fun getItemCount(): Int = messages.size

        override fun onBindViewHolder(holder: Holder, position: Int, payloads: MutableList<Any>) {
            if (payloads.isNotEmpty() && payloads.all { it == PAYLOAD_STREAM_TEXT }) {
                bindStreamContent(holder, position)
                return
            }
            super.onBindViewHolder(holder, position, payloads)
        }

        private fun resolveAssistantDisplay(
            msg: ChatMessage,
            isStreamingItem: Boolean
        ): CachedAssistantMessage {
            val extraReasoning = reasoningByMessageId[msg.id].orEmpty()
            val cached = formattedMessageCache[msg.id]
            if (cached != null &&
                cached.rawContent == msg.content &&
                cached.extraReasoning == extraReasoning &&
                cached.isStreaming == isStreamingItem
            ) {
                return cached
            }
            val split = AiMessageFormatter.splitThinkingAndAnswer(
                rawContent = msg.content,
                extraReasoning = extraReasoning,
                isStreaming = isStreamingItem
            )
            val visibleAnswer = resolveVisibleAnswer(split)
            val colors = resolveMarkdownColors()
            val formattedAnswer = AiMessageFormatter.formatMarkdown(
                text = visibleAnswer,
                codeBgColor = colors.codeBg,
                codeTextColor = colors.codeText,
                boldColor = colors.boldColor
            )
            val entry = CachedAssistantMessage(
                rawContent = msg.content,
                extraReasoning = extraReasoning,
                isStreaming = isStreamingItem,
                split = split,
                visibleAnswer = visibleAnswer,
                formattedAnswer = formattedAnswer
            )
            formattedMessageCache[msg.id] = entry
            return entry
        }

        private fun bindStreamContent(holder: Holder, position: Int) {
            val msg = messages[position]
            val isUser = msg.role.equals("user", ignoreCase = true)
            val isStreamingItem = streamingFlag && position == streamingAssistantIndex
            val display = if (!isUser) resolveAssistantDisplay(msg, isStreamingItem) else null
            val split = display?.split

            // Katlanabilir düşünme süreci
            val hasThinking = split != null && split.thinkingText.isNotEmpty()
            val isExpanded = msg.id in expandedThinkingIds
            holder.thinkingToggle.visibility = if (hasThinking) View.VISIBLE else View.GONE
            holder.thinkingText.visibility = if (hasThinking && isExpanded) View.VISIBLE else View.GONE
            if (hasThinking && split != null) {
                holder.thinkingToggle.text = context.getString(
                    when {
                        isExpanded -> R.string.ai_thinking_hide
                        split.isThinkingInProgress -> R.string.ai_thinking_live
                        else -> R.string.ai_thinking_show
                    }
                )
                holder.thinkingText.text = split.thinkingText
                holder.thinkingToggle.setOnClickListener {
                    if (!expandedThinkingIds.add(msg.id)) {
                        expandedThinkingIds.remove(msg.id)
                    }
                    val adapterPos = holder.bindingAdapterPosition
                    if (adapterPos != RecyclerView.NO_POSITION) {
                        notifyItemChanged(adapterPos, PAYLOAD_STREAM_TEXT)
                    }
                }
            } else {
                holder.thinkingToggle.setOnClickListener(null)
            }

            val visibleAnswer = if (isUser) msg.content else (display?.visibleAnswer ?: msg.content.ifEmpty { "…" })
            holder.contentText.visibility = if (visibleAnswer.isEmpty()) View.GONE else View.VISIBLE
            holder.contentText.text = if (isUser) {
                visibleAnswer
            } else {
                display?.formattedAnswer ?: visibleAnswer
            }

            // Uzun basışta temiz yanıtı panoya kopyala.
            val copyTarget = if (isUser) msg.content else (split?.answerText?.ifEmpty { msg.content } ?: msg.content)
            holder.bubble.setOnLongClickListener {
                copyToClipboard(copyTarget)
                true
            }
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val msg = messages[position]
            val isUser = msg.role.equals("user", ignoreCase = true)
            val maxTextWidth = maxBubbleTextWidthPx()

            val flat = ThemeRes.bool(context, R.attr.visionFlat)
            holder.row.gravity = if (isUser && !flat) Gravity.END else Gravity.START
            holder.roleLabel.visibility = if (flat) View.GONE else View.VISIBLE
            holder.contentText.textSize = when {
                !flat -> 15f
                isUser -> 25f
                else -> 17f
            }
            holder.contentText.maxWidth = maxTextWidth
            holder.thinkingText.maxWidth = maxTextWidth

            holder.roleLabel.text = context.getString(
                if (isUser) R.string.ai_role_user else R.string.ai_role_assistant
            )
            holder.modelLabel.text = if (!isUser && msg.model.isNotBlank()) msg.model else ""
            holder.modelLabel.visibility = if (!isUser && msg.model.isNotBlank()) View.VISIBLE else View.GONE
            holder.timeLabel.text = if (msg.timestampMs > 0L) timeFormat.format(Date(msg.timestampMs)) else ""

            val amberPrimary = ContextCompat.getColor(context, R.color.night_amber_primary)
            val amberSecondary = ContextCompat.getColor(context, R.color.night_amber_secondary)
            val amberMuted = ContextCompat.getColor(context, R.color.night_amber_muted)

            if (isNightMode) {
                holder.bubble.background = ContextCompat.getDrawable(context, R.drawable.bg_night_flat)
                holder.roleLabel.setTextColor(if (isUser) amberPrimary else amberSecondary)
                holder.modelLabel.setTextColor(amberMuted)
                holder.timeLabel.setTextColor(amberMuted)
                holder.thinkingToggle.background = ContextCompat.getDrawable(context, R.drawable.bg_night_flat)
                holder.thinkingToggle.setTextColor(amberSecondary)
                holder.thinkingText.background = ContextCompat.getDrawable(context, R.drawable.bg_night_flat)
                holder.thinkingText.setTextColor(amberMuted)
                holder.contentText.setTextColor(amberPrimary)
            } else {
                val accent = ThemeRes.color(context, R.attr.visionAccent)
                if (isUser) {
                    holder.bubble.background = ContextCompat.getDrawable(context, R.drawable.bg_night_flat)
                } else {
                    holder.bubble.background = ThemeRes.drawable(context, R.attr.visionCardDrawable)
                }
                holder.roleLabel.setTextColor(
                    if (isUser) accent else ThemeRes.color(context, R.attr.visionTextSecondary)
                )
                holder.modelLabel.setTextColor(ThemeRes.color(context, R.attr.visionTextMuted))
                holder.timeLabel.setTextColor(ThemeRes.color(context, R.attr.visionTextMuted))
                holder.thinkingToggle.background = ThemeRes.drawable(context, R.attr.visionBadgeNeutralDrawable)
                holder.thinkingToggle.setTextColor(ThemeRes.color(context, R.attr.visionTextSecondary))
                holder.thinkingText.background = ThemeRes.drawable(context, R.attr.visionCardAltDrawable)
                holder.thinkingText.setTextColor(ThemeRes.color(context, R.attr.visionTextMuted))
                holder.contentText.setTextColor(ThemeRes.color(context, R.attr.visionTextBody))
            }

            // Editöryel temalar: balon yok; soru büyük yazı, yanıt düz metin.
            if (flat) {
                holder.bubble.background = null
                if (isUser && !isNightMode) {
                    holder.contentText.setTextColor(ThemeRes.color(context, R.attr.visionTextPrimary))
                }
            }

            if (ThemeRes.bool(context, R.attr.visionIsMonospace)) {
                holder.roleLabel.typeface = Typeface.MONOSPACE
                holder.modelLabel.typeface = Typeface.MONOSPACE
                holder.timeLabel.typeface = Typeface.MONOSPACE
                holder.thinkingToggle.typeface = Typeface.MONOSPACE
                holder.contentText.typeface = Typeface.MONOSPACE
            }

            bindStreamContent(holder, position)
        }
    }

    companion object {
        private const val CLAUDE_PACKAGE = "com.anthropic.claude"
        private const val ANTIGRAVITY_PACKAGE = "com.google.android.apps.antigravity"
        const val PAYLOAD_STREAM_TEXT = "stream_text"
        const val BALANCED_FLUSH_MS = 100L
        const val RICH_FLUSH_MS = 80L
    }
}
