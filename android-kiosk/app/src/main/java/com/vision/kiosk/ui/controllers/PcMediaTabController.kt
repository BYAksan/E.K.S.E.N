package com.vision.kiosk.ui.controllers

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.RenderEffect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.text.TextUtils
import android.util.Base64
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.doOnPreDraw
import com.vision.kiosk.media.MediaProtocol
import com.vision.kiosk.R
import com.vision.kiosk.data.VisionPrefs
import com.vision.kiosk.model.ConnectedPcInfo
import com.vision.kiosk.media.MediaSessionSelector
import com.vision.kiosk.model.MediaCommand
import com.vision.kiosk.model.MediaDisplaySnapshot
import com.vision.kiosk.model.MediaKind
import com.vision.kiosk.model.MediaPlaybackStatus
import com.vision.kiosk.model.MediaState
import com.vision.kiosk.ui.MediaDisplayHelper
import com.vision.kiosk.ui.ResponsiveMetrics
import com.vision.kiosk.ui.ThemeRes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * PC & Medya sekmesi kontrolörü (Vision v2.1 — Medya v2.1).
 * - Bağlı PC seçici çipleri + `Toplantıda / On Air` rozeti..
 * - Medya alt sekmesi: Responsive yüksek kaliteli kapak (`MAX_ARTWORK_PX = 720`, `ARGB_8888`),
 *   canlı ilerleme çubuğu (`SeekBar` + 1 Hz yerel interpolasyon), `Vol-` / `Mute` / `Vol+` şeridi
 *   ve kapak kenar rengine uyumlu sakin sahne arka planı.
 */
class PcMediaTabController(
    private val root: View,
    private val prefs: VisionPrefs,
    private val lifecycleScope: CoroutineScope,
    private val getPairingPin: () -> String,
    private val onGenerateNewPin: () -> String,
    private val getLocalIp: () -> String?,
    private val onSendCommand: (MediaCommand, String?) -> Boolean,
    private val onSelectPc: (String?) -> Unit = {},
    private val getServerError: () -> String? = { null },
    private val onSeek: (Long, String?) -> Boolean = { _, _ -> false },
    private val onSelectSource: (String, String?) -> Boolean = { _, _ -> false }
) {
    private val context: Context = root.context
    private val density: Float = context.resources.displayMetrics.density

    private val pcSelectorContainer: LinearLayout = root.findViewById(R.id.pcSelectorContainer)
    private val sourceRow: LinearLayout = root.findViewById(R.id.mediaSourceRow)
    private val headerBar: View = root.findViewById(R.id.pcMediaHeaderBar)
    private val rootView: View = root.findViewById(R.id.pcMediaRoot) ?: root
    private val controlsRow: View = root.findViewById(R.id.mediaControlsRow)
    private val ruleView: View = root.findViewById(R.id.mediaRule)
    private val extrasBar: View = root.findViewById(R.id.mediaExtrasBar)
    /** Medya ekranı araç çubuklarının görünürlüğü (içerik dokunuşuyla açılır, süre sonunda gizlenir). */
    private var toolsVisible = true
    /** Araçlar gizlenip açılırken sahne kayarak yerine gider; bu sırada anlık konumlama yapılmaz. */
    private var stageMoving = false
    private val joinHint: TextView = root.findViewById(R.id.mediaJoinHint)
    private val presenceBadge: LinearLayout = root.findViewById(R.id.pcPresenceBadge)
    private val presenceDot: View = root.findViewById(R.id.pcPresenceDot)
    private val presenceText: TextView = root.findViewById(R.id.pcPresenceText)

    private val mediaSubContainer: LinearLayout = root.findViewById(R.id.pcMediaSubContainer)
    private val nightClock: TextView = root.findViewById(R.id.mediaNightClock)
    private val activeContainer: LinearLayout = root.findViewById(R.id.mediaActiveContainer)
    private val artworkColumn: FrameLayout = root.findViewById(R.id.mediaArtworkColumn)
    private val artworkFrame: FrameLayout = root.findViewById(R.id.mediaArtworkFrame)
    private val artworkImage: ImageView = root.findViewById(R.id.mediaArtworkImage)
    private val artworkFallback: ImageView = root.findViewById(R.id.mediaArtworkFallback)
    private val infoColumn: LinearLayout = root.findViewById(R.id.mediaInfoColumn)
    private val sourceBadge: LinearLayout = root.findViewById(R.id.mediaSourceBadge)
    private val statusDot: View = root.findViewById(R.id.mediaStatusDot)
    private val sourceText: TextView = root.findViewById(R.id.mediaSourceText)
    private val titleText: TextView = root.findViewById(R.id.mediaTitle)
    private val artistText: TextView = root.findViewById(R.id.mediaArtist)
    private val progressRow: LinearLayout = root.findViewById(R.id.mediaProgressRow)
    private val seekBar: SeekBar = root.findViewById(R.id.mediaSeekBar)
    private val positionText: TextView = root.findViewById(R.id.mediaPositionText)
    private val durationText: TextView = root.findViewById(R.id.mediaDurationText)
    private val btnPrev: ImageButton = root.findViewById(R.id.btnMediaPrev)
    private val btnPlayPause: ImageButton = root.findViewById(R.id.btnMediaPlayPause)
    private val btnNext: ImageButton = root.findViewById(R.id.btnMediaNext)
    private val btnVolDown: ImageButton = root.findViewById(R.id.btnMediaVolDown)
    private val btnVolMute: ImageButton = root.findViewById(R.id.btnMediaVolMute)
    private val btnVolUp: ImageButton = root.findViewById(R.id.btnMediaVolUp)

    private val pairingCard: LinearLayout = root.findViewById(R.id.mediaPairingCard)
    private val pairingIcon: ImageView = root.findViewById(R.id.mediaPairingIcon)
    private val pairingTitle: TextView = root.findViewById(R.id.mediaPairingTitle)
    private val pairingSubtitle: TextView = root.findViewById(R.id.mediaPairingSubtitle)
    private val pairingDivider: View = root.findViewById(R.id.mediaPairingDivider)
    private val endpointLabel: TextView = root.findViewById(R.id.mediaEndpointLabel)
    private val endpointValue: TextView = root.findViewById(R.id.mediaEndpointValue)
    private val pinLabel: TextView = root.findViewById(R.id.mediaPinLabel)
    private val pinValue: TextView = root.findViewById(R.id.mediaPinValue)
    private val btnNewPin: TextView = root.findViewById(R.id.btnNewMediaPin)
    private val connectedCountText: TextView = root.findViewById(R.id.mediaConnectedCount)

    private val renderState = PcMediaRenderState()
    private val nightActive: Boolean
        get() = renderState.nightActive
    private val isTabVisible: Boolean
        get() = renderState.isTabVisible
    private var snapshot: MediaDisplaySnapshot = MediaDisplaySnapshot()
    private var connectedPcs: List<ConnectedPcInfo> = emptyList()
    private var selectedDeviceId: String? = prefs.selectedPcDeviceId.ifBlank { null }

    private var currentArtBitmap: Bitmap? = null
    private var currentArtHash: String = ""
    private var pendingArtHash: String = ""
    private var currentStageColor: Int? = null
    private var artDecodeJob: Job? = null

    private var basePositionMs: Long = 0L
    private var baseDurationMs: Long = 0L
    private var basePositionSyncedAtMs: Long = 0L
    private var isUserSeeking: Boolean = false

    private val progressTickRunnable = object : Runnable {
        override fun run() {
            if (!shouldRunProgressTick()) return
            updateProgressDisplay()
            root.postDelayed(this, PROGRESS_TICK_MS)
        }
    }

    init {
        btnPrev.setOnClickListener { onSendCommand(MediaCommand.PREVIOUS, targetDeviceId()) }
        btnPlayPause.setOnClickListener { onSendCommand(MediaCommand.PLAY_PAUSE, targetDeviceId()) }
        btnNext.setOnClickListener { onSendCommand(MediaCommand.NEXT, targetDeviceId()) }
        btnVolDown.setOnClickListener { onSendCommand(MediaCommand.VOLUME_DOWN, targetDeviceId()) }
        btnVolMute.setOnClickListener { onSendCommand(MediaCommand.VOLUME_MUTE, targetDeviceId()) }
        btnVolUp.setOnClickListener { onSendCommand(MediaCommand.VOLUME_UP, targetDeviceId()) }

        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser && baseDurationMs > 0L) {
                    val targetMs = (baseDurationMs * progress) / SEEK_BAR_MAX
                    positionText.text = formatTimeMs(targetMs)
                }
            }

            override fun onStartTrackingTouch(sb: SeekBar?) {
                isUserSeeking = true
            }

            override fun onStopTrackingTouch(sb: SeekBar?) {
                val targetMs = if (baseDurationMs > 0L) {
                    (baseDurationMs * (sb?.progress ?: 0)) / SEEK_BAR_MAX
                } else 0L
                isUserSeeking = false
                basePositionMs = targetMs
                basePositionSyncedAtMs = SystemClock.elapsedRealtime()
                positionText.text = formatTimeMs(targetMs)
                onSeek(targetMs, targetDeviceId())
            }
        })

        btnNewPin.setOnClickListener {
            val newPin = onGenerateNewPin()
            pinValue.text = newPin
            renderPairingCard()
        }

        val recenter = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (!stageMoving) mediaSubContainer.translationY = stageOffsetY()
        }
        mediaSubContainer.addOnLayoutChangeListener(recenter)
        activeContainer.addOnLayoutChangeListener(recenter)

        applyTheme()
        renderAll()
    }

    fun updateState(
        snapshot: MediaDisplaySnapshot,
        connectedPcs: List<ConnectedPcInfo>,
        selectedDeviceId: String?
    ) {
        val prevState = this.snapshot.activeState
        val nextState = snapshot.activeState
        this.snapshot = snapshot
        this.connectedPcs = connectedPcs
        this.selectedDeviceId = selectedDeviceId?.trim()?.ifEmpty { null }

        if (nextState != null) {
            val trackChanged = prevState?.title != nextState.title ||
                prevState.artist != nextState.artist ||
                prevState.deviceId != nextState.deviceId
            if (trackChanged || !isUserSeeking) {
                basePositionMs = nextState.positionMs.coerceAtLeast(0L)
                baseDurationMs = nextState.durationMs.coerceAtLeast(0L)
                basePositionSyncedAtMs = SystemClock.elapsedRealtime()
            }
        } else {
            basePositionMs = 0L
            baseDurationMs = 0L
            basePositionSyncedAtMs = 0L
        }
        if (!renderState.onStateUpdated()) return
        renderAll()
    }

    fun refreshPairingInfo() {
        if (!renderState.onPairingRefreshRequested()) return
        renderPairingCard()
    }

    fun updateNightClock(timeText: String) {
        if (renderState.onNightClockUpdated(timeText)) {
            nightClock.text = timeText
        }
    }

    fun applyNightMode(enabled: Boolean) {
        if (!renderState.onNightModeChanged(enabled)) return
        applyTheme()
        renderAll()
    }

    fun applyTheme() {
        val textPrimary = if (nightActive) nightPrimary() else ThemeRes.color(context, R.attr.visionTextPrimary)
        val textSecondary = if (nightActive) nightSecondary() else ThemeRes.color(context, R.attr.visionTextSecondary)
        val textMuted = if (nightActive) nightMuted() else ThemeRes.color(context, R.attr.visionTextMuted)
        val accent = if (nightActive) nightPrimary() else ThemeRes.color(context, R.attr.visionAccent)
        val rootBlack = ContextCompat.getColor(context, R.color.night_root_black)

        nightClock.visibility = if (nightActive) View.VISIBLE else View.GONE
        nightClock.setTextColor(nightPrimary())
        nightClock.alpha = 1.0f

        renderPcChips()
        renderPresenceBadge()

        val seekTint = ColorStateList.valueOf(accent)
        (seekBar as? com.vision.kiosk.ui.RulerSeekBar)?.nightMode = nightActive
        seekBar.progressTintList = seekTint
        seekBar.thumbTintList = seekTint
        seekBar.progressBackgroundTintList = ColorStateList.valueOf(textMuted)
        positionText.setTextColor(textMuted)
        durationText.setTextColor(textMuted)

        if (nightActive) {
            artDecodeJob?.cancel()
            artDecodeJob = null
            clearArtworkBitmap()
            artworkColumn.visibility = View.GONE
            infoColumn.gravity = Gravity.CENTER_HORIZONTAL
            infoColumn.setPaddingRelative(0, 0, 0, 0)
            titleText.gravity = Gravity.CENTER_HORIZONTAL
            artistText.gravity = Gravity.CENTER_HORIZONTAL

            sourceBadge.setBackgroundColor(rootBlack)
            sourceBadge.alpha = 1.0f
            sourceText.setTextColor(textSecondary)
            titleText.setTextColor(textPrimary)
            artistText.setTextColor(textSecondary)

            val nightTint = ColorStateList.valueOf(textPrimary)
            for (btn in listOf(btnPrev, btnPlayPause, btnNext, btnVolDown, btnVolMute, btnVolUp)) {
                btn.setBackgroundResource(
                    if (btn === btnPlayPause) R.drawable.bg_night_ring else R.drawable.bg_night_flat
                )
                btn.imageTintList = nightTint
                btn.alpha = 1.0f
            }

            pairingCard.setBackgroundResource(R.drawable.bg_night_flat)
            pairingCard.alpha = 1.0f
            pairingIcon.imageTintList = ColorStateList.valueOf(textSecondary)
            pairingTitle.setTextColor(textPrimary)
            pairingSubtitle.setTextColor(textSecondary)
            pairingDivider.setBackgroundColor(textMuted)
            endpointLabel.setTextColor(textMuted)
            endpointValue.setTextColor(textPrimary)
            pinLabel.setTextColor(textMuted)
            pinValue.setBackgroundColor(rootBlack)
            pinValue.setTextColor(textPrimary)
            btnNewPin.setBackgroundResource(R.drawable.bg_night_line_strong)
            btnNewPin.setTextColor(textPrimary)
            connectedCountText.setBackgroundColor(rootBlack)
            connectedCountText.setTextColor(textSecondary)

        } else {
            artworkColumn.visibility = View.VISIBLE
            infoColumn.gravity = Gravity.CENTER_HORIZONTAL
            infoColumn.setPaddingRelative(0, 0, 0, 0)
            titleText.gravity = Gravity.CENTER_HORIZONTAL
            artistText.gravity = Gravity.CENTER_HORIZONTAL

            sourceBadge.background = ThemeRes.drawable(context, R.attr.visionBadgeNeutralDrawable)
            sourceBadge.alpha = 1.0f
            sourceText.setTextColor(textSecondary)
            titleText.setTextColor(textPrimary)
            artistText.setTextColor(textSecondary)

            btnPrev.background = ThemeRes.drawable(context, R.attr.visionButtonDrawable)
            btnPrev.imageTintList = ColorStateList.valueOf(textPrimary)
            btnPrev.alpha = 1.0f

            btnPlayPause.background = ThemeRes.drawable(context, R.attr.visionHeroDrawable)
            btnPlayPause.imageTintList = ColorStateList.valueOf(
                ThemeRes.color(context, R.attr.visionHeroTint)
            )
            btnPlayPause.alpha = 1.0f

            btnNext.background = ThemeRes.drawable(context, R.attr.visionButtonDrawable)
            btnNext.imageTintList = ColorStateList.valueOf(textPrimary)
            btnNext.alpha = 1.0f

            for (btn in listOf(btnVolDown, btnVolMute, btnVolUp)) {
                btn.background = ThemeRes.drawable(context, R.attr.visionButtonDrawable)
                btn.imageTintList = ColorStateList.valueOf(textSecondary)
                btn.alpha = 1.0f
            }

            pairingCard.background = ThemeRes.drawable(context, R.attr.visionCardDrawable)
            pairingCard.alpha = 1.0f
            pairingIcon.imageTintList = ColorStateList.valueOf(accent)
            pairingTitle.setTextColor(textPrimary)
            pairingSubtitle.setTextColor(textSecondary)
            pairingDivider.setBackgroundColor(ThemeRes.color(context, R.attr.visionDividerColor))
            endpointLabel.setTextColor(textMuted)
            endpointValue.setTextColor(textPrimary)
            pinLabel.setTextColor(textMuted)
            pinValue.background = ThemeRes.drawable(context, R.attr.visionBadgeNeutralDrawable)
            pinValue.setTextColor(accent)
            btnNewPin.background = ThemeRes.drawable(context, R.attr.visionPrimaryButtonDrawable)
            btnNewPin.setTextColor(ThemeRes.color(context, R.attr.visionPrimaryButtonTextColor))
            connectedCountText.background = ThemeRes.drawable(context, R.attr.visionBadgeNeutralDrawable)
            connectedCountText.setTextColor(textSecondary)

        }

        applyStage()
        renderState.onThemeApplied()
    }

    fun onTabShown() {
        val action = renderState.onTabShown()
        if (action.applyTheme) {
            applyTheme()
        }
        action.nightClockTextToApply?.let { nightClock.text = it }
        if (action.renderAll) {
            renderAll()
        } else {
            restartProgressTickIfNeeded()
        }
    }

    fun onTabHidden() {
        renderState.onTabHidden()
        root.removeCallbacks(progressTickRunnable)
        artDecodeJob?.cancel()
        artDecodeJob = null
    }

    fun release() {
        renderState.onTabHidden()
        root.removeCallbacks(progressTickRunnable)
        artDecodeJob?.cancel()
        artDecodeJob = null
        clearArtworkBitmap()
    }

    private fun renderAll() {
        renderPcChips()
        renderPresenceBadge()
        applyPairingCardWidth()

        nightClock.visibility = if (nightActive) View.VISIBLE else View.GONE
        val activeState = snapshot.activeState
        if (activeState != null) {
            mediaSubContainer.visibility = View.VISIBLE
            activeContainer.visibility = View.VISIBLE
            pairingCard.visibility = View.GONE
            renderMediaActive(activeState)
        } else {
            artDecodeJob?.cancel()
            artDecodeJob = null
            clearArtworkBitmap()
            activeContainer.visibility = View.GONE
            mediaSubContainer.visibility = if (nightActive) View.VISIBLE else View.GONE
            pairingCard.visibility = View.VISIBLE
            renderPairingCard()
        }
        applyStage()
        restartProgressTickIfNeeded()
    }

    private fun renderPresenceBadge() {
        val activePc = resolveSelectedPc()
        val presence = activePc?.presence
        if (presence?.inMeeting == true) {
            val label = if (presence.app.isNotBlank()) {
                context.getString(R.string.pc_media_presence_on_air_fmt, presence.app)
            } else {
                context.getString(R.string.pc_media_presence_on_air)
            }
            presenceText.text = label
            if (nightActive) {
                presenceBadge.setBackgroundResource(R.drawable.bg_night_flat)
                presenceDot.backgroundTintList = ColorStateList.valueOf(nightPrimary())
                presenceText.setTextColor(nightPrimary())
            } else {
                val danger = ThemeRes.color(context, R.attr.visionDanger)
                presenceBadge.background = ThemeRes.drawable(context, R.attr.visionDangerButtonDrawable)
                presenceDot.backgroundTintList = ColorStateList.valueOf(danger)
                presenceText.setTextColor(danger)
            }
            presenceBadge.visibility = View.VISIBLE
        } else {
            presenceBadge.visibility = View.GONE
        }
    }

    private fun renderPcChips() {
        pcSelectorContainer.removeAllViews()
        if (connectedPcs.isEmpty()) {
            val emptyLabel = TextView(context).apply {
                text = context.getString(R.string.pc_media_no_pc)
                textSize = 12f
                setTextColor(
                    if (nightActive) nightMuted() else ThemeRes.color(context, R.attr.visionTextMuted)
                )
                setPadding(dp(8), dp(8), dp(8), dp(8))
            }
            pcSelectorContainer.addView(emptyLabel)
            return
        }

        val activeId = targetDeviceId()
        connectedPcs.forEachIndexed { idx, pc ->
            val isSelected = pc.deviceId == activeId
            val label = if (pc.osName.isNotBlank()) {
                context.getString(R.string.pc_media_pc_chip_os_fmt, pc.deviceName, pc.osName)
            } else {
                pc.deviceName
            }
            val chip = TextView(context).apply {
                text = label
                textSize = 12f
                setTypeface(typeface, Typeface.BOLD)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.CENTER
                minHeight = dp(48)
                setPadding(dp(14), dp(8), dp(14), dp(8))
                if (nightActive) {
                    background = if (isSelected) {
                        ContextCompat.getDrawable(context, R.drawable.bg_night_line_strong)
                    } else null
                    setTextColor(if (isSelected) nightPrimary() else nightSecondary())
                } else {
                    background = ThemeRes.drawable(
                        context,
                        if (isSelected) R.attr.visionPillActiveDrawable else R.attr.visionPillInactiveDrawable
                    )
                    setTextColor(
                        ThemeRes.color(
                            context,
                            if (isSelected) R.attr.visionPillActiveTextColor else R.attr.visionTextSecondary
                        )
                    )
                }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    if (idx > 0) marginStart = dp(8)
                }
                isClickable = true
                isFocusable = true
                ThemeRes.applyInteractiveForeground(this, clipToBackgroundOutline = true)
                setOnClickListener {
                    selectedDeviceId = pc.deviceId
                    prefs.selectedPcDeviceId = pc.deviceId
                    onSelectPc(pc.deviceId)
                    renderAll()
                }
            }
            pcSelectorContainer.addView(chip)
        }
    }

    private fun renderMediaActive(state: MediaState) {
        artworkColumn.visibility = if (nightActive) View.GONE else View.VISIBLE
        sourceText.text = MediaDisplayHelper.formatSourceLabel(state.deviceName, state.app)

        val dotColor = if (nightActive) {
            ContextCompat.getColor(
                context,
                if (state.status == MediaPlaybackStatus.PLAYING) {
                    R.color.night_amber_primary
                } else {
                    R.color.night_amber_muted
                }
            )
        } else {
            ThemeRes.color(
                context,
                if (state.status == MediaPlaybackStatus.PLAYING) {
                    R.attr.visionSuccess
                } else {
                    R.attr.visionWarning
                }
            )
        }
        statusDot.backgroundTintList = ColorStateList.valueOf(dotColor)
        renderSourceChoices(state)
        updateJoinHint()
        titleText.text = state.title
        artistText.text = state.artist

        if (baseDurationMs > 0L) {
            progressRow.visibility = View.VISIBLE
            updateProgressDisplay()
        } else {
            progressRow.visibility = View.GONE
        }

        val isPlaying = state.status == MediaPlaybackStatus.PLAYING
        btnPlayPause.setImageResource(
            if (isPlaying) R.drawable.ic_media_pause else R.drawable.ic_media_play
        )
        btnPlayPause.contentDescription =
            context.getString(if (isPlaying) R.string.media_pause_cd else R.string.media_play_cd)

        if (!nightActive) {
            val side = (context.resources.configuration.screenHeightDp - 310).coerceIn(140, 320)
            val targetW = dp(if (MediaDisplayHelper.isWideAspect(state)) side * 16 / 9 else side)
            val targetH = dp(side)
            val lp = artworkFrame.layoutParams
            if (lp.width != targetW || lp.height != targetH) {
                lp.width = targetW
                lp.height = targetH
                artworkFrame.layoutParams = lp
            }
        }
        updateArtwork(state)
    }

    /** PC'de birden fazla kaynak açıksa (Spotify, tarayıcı...) aralarında seçim sunar. */
    private fun renderSourceChoices(state: MediaState) {
        val choices = state.sources
        sourceRow.visibility = if (choices.size > 1) View.VISIBLE else View.GONE
        sourceBadge.visibility = if (choices.size > 1) View.GONE else View.VISIBLE
        sourceRow.removeAllViews()
        if (choices.size <= 1) return
        choices.forEach { name ->
            val selected = name == state.app
            val chip = TextView(context).apply {
                text = name
                textSize = 15f
                gravity = Gravity.CENTER
                minHeight = dp(48)
                minWidth = dp(88)
                setPadding(dp(14), 0, dp(14), 0)
                if (nightActive) {
                    background = if (selected) {
                        ContextCompat.getDrawable(context, R.drawable.bg_night_line_strong)
                    } else null
                    setTextColor(if (selected) nightPrimary() else nightSecondary())
                } else {
                    background = ThemeRes.drawable(
                        context,
                        if (selected) R.attr.visionPillActiveDrawable else R.attr.visionPillInactiveDrawable
                    )
                    setTextColor(
                        ThemeRes.color(
                            context,
                            if (selected) R.attr.visionPillActiveTextColor else R.attr.visionTextSecondary
                        )
                    )
                }
                isClickable = true
                isFocusable = true
                ThemeRes.applyInteractiveForeground(this, clipToBackgroundOutline = true)
                setOnClickListener { onSelectSource(name, targetDeviceId()) }
            }
            sourceRow.addView(chip)
        }
    }

    private fun shouldRunProgressTick(): Boolean =
        isTabVisible &&
            baseDurationMs > 0L &&
            snapshot.activeState?.status == MediaPlaybackStatus.PLAYING

    private fun restartProgressTickIfNeeded() {
        root.removeCallbacks(progressTickRunnable)
        if (shouldRunProgressTick()) {
            root.postDelayed(progressTickRunnable, PROGRESS_TICK_MS)
        }
    }

    fun setToolsVisible(visible: Boolean) {
        if (toolsVisible == visible) return
        toolsVisible = visible
        if (!mediaSubContainer.isShown || !mediaSubContainer.isLaidOut) {
            applyStage()
            return
        }
        mediaSubContainer.animate().cancel()
        stageMoving = false
        val from = IntArray(2).also { mediaSubContainer.getLocationOnScreen(it) }
        stageMoving = true
        applyStage()
        // Ray ve düğmeler yerleşimi hemen değiştirir; sahne eski yerinden yenisine kaydırılır.
        mediaSubContainer.doOnPreDraw { stage ->
            val now = IntArray(2).also { stage.getLocationOnScreen(it) }
            stage.translationX += (from[0] - now[0]).toFloat()
            stage.translationY += (from[1] - now[1]).toFloat()
            stage.animate()
                .translationX(0f)
                .translationY(stageOffsetY())
                .setDuration(STAGE_MOVE_MS)
                .withEndAction {
                    stageMoving = false
                    stage.translationY = stageOffsetY()
                }
                .start()
        }
    }

    /** Araçlar gizliyken kapak ve yazıyı ekranın dikey ortasına getiren kaydırma miktarı. */
    private fun stageOffsetY(): Float {
        if (toolsVisible || snapshot.activeState == null) return 0f
        val first = if (nightClock.visibility == View.VISIBLE) nightClock else activeContainer
        val contentTop = mediaSubContainer.top + first.top
        val contentBottom = mediaSubContainer.top + activeContainer.top + infoColumn.top + artistText.bottom
        return (rootView.height - contentTop - contentBottom) / 2f
    }

    /**
     * Gündüz medya sahnesi: tüm alan kapağın kenar rengine boyanır, ortada yalnız kapak, çizgi,
     * başlık ve sanatçı kalır. Düğmeler ve ek kontroller sol rayla birlikte görünüp kaybolur.
     */
    private fun applyStage() {
        val media = snapshot.activeState != null
        val stage = media && !nightActive
        val showTools = !media || toolsVisible

        headerBar.visibility = if (showTools) View.VISIBLE else View.INVISIBLE
        extrasBar.visibility = if (media && showTools) View.VISIBLE else View.GONE
        controlsRow.visibility = if (showTools) View.VISIBLE else View.INVISIBLE
        ruleView.visibility = if (stage) View.VISIBLE else View.GONE

        val panel = if (stage) {
            GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(ThemeRes.color(context, R.attr.visionBackground))
            }
        } else null
        headerBar.background = panel
        extrasBar.background = panel?.constantState?.newDrawable()

        if (!stage) {
            rootView.background = null
            return
        }
        val background = currentStageColor ?: ThemeRes.color(context, R.attr.visionBackground)
        val ink = currentStageColor?.let { MediaDisplayHelper.inkFor(it) }
            ?: ThemeRes.color(context, R.attr.visionTextPrimary)
        rootView.setBackgroundColor(background)
        ruleView.setBackgroundColor(ink)
        titleText.setTextColor(ink)
        artistText.setTextColor(ink)
        for (button in listOf(btnPrev, btnNext)) {
            button.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setStroke(dp(1), ink)
            }
            button.imageTintList = ColorStateList.valueOf(ink)
        }
        btnPlayPause.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(ink)
        }
        btnPlayPause.imageTintList = ColorStateList.valueOf(background)
    }

    private fun updateJoinHint() {
        val text = context.getString(
            R.string.media_join_hint_fmt,
            "${getLocalIp()}:${MediaProtocol.DEFAULT_PORT}",
            getPairingPin()
        )
        if (joinHint.text.toString() != text) joinHint.text = text
        joinHint.setTextColor(if (nightActive) nightMuted() else ThemeRes.color(context, R.attr.visionTextMuted))
    }

    private fun updateProgressDisplay() {
        updateJoinHint()
        if (baseDurationMs <= 0L || isUserSeeking) return
        val isPlaying = snapshot.activeState?.status == MediaPlaybackStatus.PLAYING
        val elapsed = if (isPlaying && basePositionSyncedAtMs > 0L) {
            (SystemClock.elapsedRealtime() - basePositionSyncedAtMs).coerceAtLeast(0L)
        } else 0L
        val currentMs = (basePositionMs + elapsed).coerceIn(0L, baseDurationMs)
        seekBar.progress = ((currentMs * SEEK_BAR_MAX) / baseDurationMs).toInt().coerceIn(0, SEEK_BAR_MAX)
        positionText.text = formatTimeMs(currentMs)
        durationText.text = formatTimeMs(baseDurationMs)
    }

    private fun formatTimeMs(ms: Long): String {
        val totalSec = (ms.coerceAtLeast(0L) / 1000L)
        val h = totalSec / 3600L
        val m = (totalSec % 3600L) / 60L
        val s = totalSec % 60L
        return if (h > 0L) {
            String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        } else {
            String.format(Locale.US, "%d:%02d", m, s)
        }
    }

    private fun applyPairingCardWidth() {
        val screenWidthDp = context.resources.configuration.screenWidthDp
        val widthDp = ResponsiveMetrics.centeredCardWidthDp(screenWidthDp, 540)
        val targetW = dp(widthDp)
        val lp = pairingCard.layoutParams
        if (lp.width != targetW) {
            lp.width = targetW
            pairingCard.layoutParams = lp
        }
    }

    private fun renderPairingCard() {
        val count = maxOf(snapshot.connectedCount, connectedPcs.size)
        val err = getServerError()

        pairingTitle.text = context.getString(
            if (count > 0) R.string.media_idle_title else R.string.media_pairing_title
        )
        pairingSubtitle.text = when {
            !err.isNullOrBlank() -> context.getString(R.string.media_server_error_fmt, err)
            prefs.selectedPcDeviceId == MediaSessionSelector.NONE -> context.getString(R.string.pc_media_off)
            count > 0 -> context.getString(R.string.media_idle_subtitle)
            else -> context.getString(R.string.media_pairing_subtitle)
        }

        val port = prefs.mediaPort
        val endpoint = MediaDisplayHelper.formatEndpoint(getLocalIp(), port)
        endpointValue.text = endpoint ?: context.getString(R.string.media_ip_unavailable, port)
        pinValue.text = getPairingPin()
        connectedCountText.text = context.getString(R.string.media_connected_count_fmt, count)
    }

    private fun updateArtwork(state: MediaState) {
        val hasValid = currentArtBitmap?.let { !it.isRecycled } == true
        when (MediaDisplayHelper.decideArtworkAction(state, nightActive, currentArtHash, hasValid)) {
            MediaDisplayHelper.ArtworkAction.HIDE_NIGHT -> {
                artDecodeJob?.cancel()
                artDecodeJob = null
                clearArtworkBitmap()
            }
            MediaDisplayHelper.ArtworkAction.SHOW_CACHED -> {
                artworkImage.setImageBitmap(currentArtBitmap)
                artworkImage.visibility = View.VISIBLE
                artworkFallback.visibility = View.GONE
                applyStage()
            }
            MediaDisplayHelper.ArtworkAction.CLEAR_FALLBACK -> {
                artDecodeJob?.cancel()
                artDecodeJob = null
                clearArtworkBitmap()
                showArtworkFallback(state.mediaKind)
            }
            MediaDisplayHelper.ArtworkAction.DECODE -> {
                val hash = state.artHash
                val b64 = state.artBase64 ?: return
                if (hash == pendingArtHash && artDecodeJob?.isActive == true) return
                pendingArtHash = hash
                artDecodeJob?.cancel()
                artDecodeJob = lifecycleScope.launch {
                    val result = withContext(Dispatchers.Default) {
                        val bmp = decodeBoundedBitmap(b64)
                        bmp to bmp?.let { sampleEdgeColor(it) }
                    }
                    val (decoded, edge) = result
                    if (!isActive || nightActive || snapshot.activeState?.artHash != hash) {
                        if (decoded != null && !decoded.isRecycled) decoded.recycle()
                        return@launch
                    }
                    pendingArtHash = ""
                    if (decoded != null) {
                        currentStageColor = edge
                        applyNewArtworkBitmap(hash, decoded)
                    } else {
                        clearArtworkBitmap()
                        showArtworkFallback(state.mediaKind)
                    }
                }
            }
        }
    }

    private fun decodeBoundedBitmap(base64Str: String): Bitmap? {
        val bytes = try {
            Base64.decode(base64Str, Base64.DEFAULT)
        } catch (_: IllegalArgumentException) {
            return null
        }
        if (bytes.isEmpty()) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val sampleSize = MediaDisplayHelper.calculateInSampleSize(
            bounds.outWidth,
            bounds.outHeight,
            maxWidth = MediaDisplayHelper.MAX_ARTWORK_PX,
            maxHeight = MediaDisplayHelper.MAX_ARTWORK_PX
        )
        val opts = BitmapFactory.Options().apply {
            inJustDecodeBounds = false
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        } catch (_: OutOfMemoryError) {
            null
        }
    }

    private fun sampleEdgeColor(bitmap: Bitmap): Int? {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return null
        val pixels = ArrayList<Int>(EDGE_SAMPLES * 4)
        for (i in 0 until EDGE_SAMPLES) {
            val x = (w - 1) * i / (EDGE_SAMPLES - 1)
            val y = (h - 1) * i / (EDGE_SAMPLES - 1)
            pixels += bitmap.getPixel(x, 0)
            pixels += bitmap.getPixel(x, h - 1)
            pixels += bitmap.getPixel(0, y)
            pixels += bitmap.getPixel(w - 1, y)
        }
        return MediaDisplayHelper.edgeColor(pixels.toIntArray())
    }

    private fun applyNewArtworkBitmap(hash: String, newBitmap: Bitmap) {
        val old = currentArtBitmap
        if (old === newBitmap) return
        artworkImage.setImageBitmap(newBitmap)
        artworkImage.visibility = View.VISIBLE
        artworkFallback.visibility = View.GONE
        currentArtBitmap = newBitmap
        currentArtHash = hash
        applyStage()
        if (old != null && !old.isRecycled) old.recycle()
    }

    private fun clearArtworkBitmap() {
        pendingArtHash = ""
        currentStageColor = null
        val old = currentArtBitmap
        currentArtBitmap = null
        currentArtHash = ""
        artworkImage.setImageDrawable(null)
        artworkImage.visibility = View.GONE
        if (old != null && !old.isRecycled) old.recycle()
    }

    private fun showArtworkFallback(kind: MediaKind) {
        artworkFallback.setImageResource(
            if (kind == MediaKind.VIDEO) R.drawable.ic_media_video else R.drawable.ic_media_music
        )
        artworkFallback.imageTintList = ColorStateList.valueOf(ThemeRes.color(context, R.attr.visionAccent))
        artworkFallback.visibility = View.VISIBLE
    }

    private fun resolveSelectedPc(): ConnectedPcInfo? {
        if (connectedPcs.isEmpty()) return null
        val target = selectedDeviceId
        if (target == MediaSessionSelector.NONE) return null
        if (!target.isNullOrBlank()) {
            connectedPcs.firstOrNull { it.deviceId == target }?.let { return it }
        }
        val activeDeviceId = snapshot.activeState?.deviceId?.takeIf { it.isNotBlank() }
        if (activeDeviceId != null) {
            connectedPcs.firstOrNull { it.deviceId == activeDeviceId }?.let { return it }
        }
        return connectedPcs.first()
    }

    private fun targetDeviceId(): String? =
        resolveSelectedPc()?.deviceId ?: snapshot.activeState?.deviceId?.takeIf { it.isNotBlank() }

    private fun nightPrimary(): Int = ContextCompat.getColor(context, R.color.night_amber_primary)
    private fun nightSecondary(): Int = ContextCompat.getColor(context, R.color.night_amber_secondary)
    private fun nightMuted(): Int = ContextCompat.getColor(context, R.color.night_amber_muted)
    private fun dp(value: Int): Int = (value * density).toInt()

    companion object {
        private const val EDGE_SAMPLES = 24
        private const val PROGRESS_TICK_MS = 1_000L
        private const val STAGE_MOVE_MS = 260L
        private const val SEEK_BAR_MAX = 1000
    }
}
