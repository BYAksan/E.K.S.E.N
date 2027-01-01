package com.vision.kiosk.ui.controllers

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.graphics.Typeface
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.vision.kiosk.R
import com.vision.kiosk.media.MediaHostRuntime
import com.vision.kiosk.model.AgentState
import com.vision.kiosk.model.PcAgent
import com.vision.kiosk.ui.AgentMascotView
import com.vision.kiosk.ui.UiKit
import com.vision.kiosk.ui.applyInteractiveControl
import com.vision.kiosk.ui.applyMinTextSize

/** AI giriş ekranının iki sekmesi: uygulama simgeleri ve bilgisayardaki etkin ajanlar. */
class AiAgentsPane(private val context: Context, root: View) {

    private val tabApps: TextView = root.findViewById(R.id.btnAiTabApps)
    private val tabAgents: TextView = root.findViewById(R.id.btnAiTabAgents)
    private val apps: View = root.findViewById(R.id.aiHub)
    private val scroll: View = root.findViewById(R.id.aiAgentsScroll)
    private val list: LinearLayout = root.findViewById(R.id.aiAgentsList)

    private val handler = Handler(Looper.getMainLooper())
    private val paneState = AiAgentsPaneState()
    private var showingAgents = false
    private var primary = 0
    private var muted = 0
    private var shown: List<PcAgent>? = null
    private val mascots = mutableListOf<AgentMascotView>()

    /** Bilgisayar susarsa satırların süresi dolsun diye ekran açıkken tazelenir. */
    private val ticker = object : Runnable {
        override fun run() {
            // Geri sayım varken saniyede bir, yoksa seyrek tazelenir.
            val delayMs = tickOnce(
                showingAgents = showingAgents,
                fetchAgents = MediaHostRuntime::getAgents,
                onRender = ::renderAgents
            )
            handler.postDelayed(this, delayMs)
        }
    }

    init {
        tabApps.setOnClickListener { select(false) }
        tabAgents.setOnClickListener { select(true) }
        select(false)
    }

    private fun select(agents: Boolean) {
        showingAgents = agents
        apps.visibility = if (agents) View.GONE else View.VISIBLE
        scroll.visibility = if (agents) View.VISIBLE else View.GONE
        styleTabs()
        render()
        if (agents) start()
    }

    fun start() {
        paneState.onStart()
        handler.removeCallbacks(ticker)
        ticker.run()
    }

    fun stop() {
        paneState.onStop()
        handler.removeCallbacks(ticker)
    }

    fun tint(primaryColor: Int, mutedColor: Int) {
        val action = paneState.onTint(primaryColor, mutedColor)
        if (!action.changed) return
        primary = primaryColor
        muted = mutedColor
        shown = null
        styleTabs()
        if (action.shouldRender) render()
    }

    private fun styleTabs() {
        for ((tab, selected) in listOf(tabApps to !showingAgents, tabAgents to showingAgents)) {
            tab.setTextColor(if (selected) primary else muted)
            tab.typeface = Typeface.create(tab.typeface, if (selected) Typeface.BOLD else Typeface.NORMAL)
        }
    }

    /** Stream Deck gibi: her ajan bir kare. Etkin ajan yoksa ekran boş kalır. */
    fun render(agents: List<PcAgent>? = null): Boolean {
        if (!showingAgents) return false
        val listToRender = agents ?: MediaHostRuntime.getAgents()
        renderAgents(listToRender)
        return hasCountdown(listToRender)
    }

    private fun renderAgents(agents: List<PcAgent>) {
        val key = agents.map { it.copy(removeAtMs = null) }
        // Liste aynıysa kareler yeniden kurulmaz; yalnız geri sayım halkası güncellenir.
        if (key == shown && mascots.size == agents.size) {
            agents.forEachIndexed { i, agent -> mascots[i].removeAtMs = agent.removeAtMs }
            return
        }
        shown = key
        mascots.clear()
        list.removeAllViews()
        for (chunk in agents.chunked(COLUMNS)) {
            val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            for (agent in chunk) {
                row.addView(
                    tile(agent),
                    LinearLayout.LayoutParams(dp(TILE_DP), WRAP).apply { setMargins(dp(8), dp(8), dp(8), dp(8)) }
                )
            }
            list.addView(row, LinearLayout.LayoutParams(WRAP, WRAP))
        }
    }

    /** Karakter uygulamayı ve durumu anlatır, altında yalnız konu yazar; seni bekleyen kare belirgin çizilir. */
    private fun tile(agent: PcAgent): View {
        val needsUser = agent.state == AgentState.WAITING || agent.state == AgentState.ERROR ||
            agent.state == AgentState.MAYBE_WAITING
        val antigravity = agent.app == "Antigravity"
        val night = primary == ContextCompat.getColor(context, R.color.night_amber_primary)
        val color = if (night) primary else
            ContextCompat.getColor(context, if (antigravity) R.color.agent_antigravity else R.color.agent_claude)
        val tile = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = GradientDrawable().apply {
                cornerRadius = dp(20).toFloat()
                setStroke(dp(if (needsUser) 3 else 1), if (needsUser) color else muted)
            }
            contentDescription = listOf(agent.app, agent.title, context.getString(label(agent.state))).joinToString(", ")
            setOnClickListener { open(agent) }
            applyInteractiveControl(
                minWidthDp = UiKit.MIN_TOUCH_TARGET_DP,
                minHeightDp = TILE_HEIGHT_DP,
                clipToBackgroundOutline = true
            )
        }
        val mascot = AgentMascotView(context, antigravity, agent.state, color)
        mascot.removeAtMs = agent.removeAtMs
        mascots.add(mascot)
        tile.addView(mascot, LinearLayout.LayoutParams(dp(112), dp(112)))
        fun text(value: String, size: Float, textColor: Int, lines: Int) = TextView(context).apply {
            text = value
            applyMinTextSize(size)
            setTextColor(textColor)
            gravity = Gravity.CENTER
            maxLines = lines
            ellipsize = TextUtils.TruncateAt.END
        }
        tile.addView(text(agent.title, 14f, primary, 2), LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(4) })
        if (agent.pcName.isNotEmpty()) tile.addView(text(agent.pcName, 12f, muted, 1), LinearLayout.LayoutParams(MATCH, WRAP))
        return tile
    }

    /** Adresi olan sohbet doğrudan açılır; yoksa ilgili uygulamanın kendisi. */
    private fun open(agent: PcAgent) {
        val antigravity = agent.app == "Antigravity"
        val pkg = if (antigravity) ANTIGRAVITY_PACKAGE else CLAUDE_PACKAGE
        val intents = listOfNotNull(
            agent.url.takeIf { it.isNotEmpty() }?.let { Intent(Intent.ACTION_VIEW, Uri.parse(it)).setPackage(pkg) },
            context.packageManager.getLaunchIntentForPackage(pkg),
            agent.url.takeIf { it.isNotEmpty() }?.let { Intent(Intent.ACTION_VIEW, Uri.parse(it)) } // tarayıcı
        )
        for (intent in intents) {
            try {
                context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return
            } catch (e: ActivityNotFoundException) {
                // sıradaki yolu dene
            }
        }
        Toast.makeText(context, R.string.ai_hub_app_missing, Toast.LENGTH_SHORT).show()
    }

    private fun label(state: AgentState): Int = when (state) {
        AgentState.WAITING -> R.string.ai_agent_waiting
        AgentState.MAYBE_WAITING -> R.string.ai_agent_maybe_waiting
        AgentState.ERROR -> R.string.ai_agent_error
        AgentState.WORKING -> R.string.ai_agent_working
        AgentState.DONE -> R.string.ai_agent_done
    }

    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()

    companion object {
        private const val CLAUDE_PACKAGE = "com.anthropic.claude"
        private const val ANTIGRAVITY_PACKAGE = "com.google.android.apps.antigravity"
        internal const val COUNTDOWN_REFRESH_MS = 1_000L
        internal const val REFRESH_MS = 10_000L
        private const val COLUMNS = 5
        private const val TILE_DP = 156
        private const val TILE_HEIGHT_DP = 180
        private const val MATCH = LinearLayout.LayoutParams.MATCH_PARENT
        private const val WRAP = LinearLayout.LayoutParams.WRAP_CONTENT

        internal fun hasCountdown(agents: List<PcAgent>): Boolean =
            agents.any { it.removeAtMs != null }

        /**
         * Tek tikte ajan listesini en fazla bir kez okur; geri sayım varsa 1 sn, yoksa [REFRESH_MS] döner.
         */
        internal fun tickOnce(
            showingAgents: Boolean,
            fetchAgents: () -> List<PcAgent>,
            onRender: (List<PcAgent>) -> Unit
        ): Long {
            if (!showingAgents) return REFRESH_MS
            val agents = fetchAgents()
            onRender(agents)
            return if (hasCountdown(agents)) COUNTDOWN_REFRESH_MS else REFRESH_MS
        }
    }
}
