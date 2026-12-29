package com.vision.kiosk.ui.controllers

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.vision.kiosk.R
import com.vision.kiosk.media.MediaHostRuntime
import com.vision.kiosk.model.AgentState
import com.vision.kiosk.model.PcAgent

/** AI giriş ekranının iki sekmesi: uygulama simgeleri ve bilgisayardaki etkin ajanlar. */
class AiAgentsPane(private val context: Context, root: View) {

    private val tabApps: TextView = root.findViewById(R.id.btnAiTabApps)
    private val tabAgents: TextView = root.findViewById(R.id.btnAiTabAgents)
    private val apps: View = root.findViewById(R.id.aiHub)
    private val scroll: View = root.findViewById(R.id.aiAgentsScroll)
    private val list: LinearLayout = root.findViewById(R.id.aiAgentsList)

    private val handler = Handler(Looper.getMainLooper())
    private var showingAgents = false
    private var primary = 0
    private var muted = 0

    /** Bilgisayar susarsa satırların süresi dolsun diye ekran açıkken tazelenir. */
    private val ticker = object : Runnable {
        override fun run() {
            render()
            // Geri sayım varken saniyede bir, yoksa seyrek tazelenir.
            val counting = showingAgents && MediaHostRuntime.getAgents().any { it.removeAtMs != null }
            handler.postDelayed(this, if (counting) 1_000L else REFRESH_MS)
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
        handler.removeCallbacks(ticker)
        ticker.run()
    }

    fun stop() = handler.removeCallbacks(ticker)

    fun tint(primaryColor: Int, mutedColor: Int) {
        primary = primaryColor
        muted = mutedColor
        styleTabs()
        render()
    }

    private fun styleTabs() {
        for ((tab, selected) in listOf(tabApps to !showingAgents, tabAgents to showingAgents)) {
            tab.setTextColor(if (selected) primary else muted)
            tab.typeface = Typeface.create(tab.typeface, if (selected) Typeface.BOLD else Typeface.NORMAL)
        }
    }

    /** Stream Deck gibi: her ajan bir kare. Etkin ajan yoksa ekran boş kalır. */
    fun render() {
        if (!showingAgents) return
        list.removeAllViews()
        for (chunk in MediaHostRuntime.getAgents().chunked(COLUMNS)) {
            val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            for (agent in chunk) {
                row.addView(
                    tile(agent),
                    LinearLayout.LayoutParams(dp(TILE_DP), dp(TILE_DP)).apply { setMargins(dp(8), dp(8), dp(8), dp(8)) }
                )
            }
            list.addView(row, LinearLayout.LayoutParams(WRAP, WRAP))
        }
    }

    /** Simge uygulamayı, altındaki yazılar konuyu ve durumu söyler; seni bekleyen kare belirgin çizilir. */
    private fun tile(agent: PcAgent): View {
        val needsUser = agent.state == AgentState.WAITING || agent.state == AgentState.ERROR ||
            agent.state == AgentState.MAYBE_WAITING
        val tile = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(10), dp(14), dp(10), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setStroke(dp(if (needsUser) 3 else 1), if (needsUser) primary else muted)
            }
            contentDescription = listOf(agent.app, agent.title, context.getString(label(agent.state))).joinToString(", ")
        }
        val antigravity = agent.app == "Antigravity"
        val icon = ImageView(context).apply {
            setImageResource(if (antigravity) R.drawable.ic_agent_antigravity else R.drawable.ic_agent_claude)
            // Uygulama rengiyle uzaktan ayırt edilir; tamamlanan soluklaşır.
            imageTintList = ColorStateList.valueOf(
                ContextCompat.getColor(context, if (antigravity) R.color.agent_antigravity else R.color.agent_claude)
            )
            alpha = if (agent.state == AgentState.DONE) 0.45f else 1f
        }
        tile.addView(icon, LinearLayout.LayoutParams(dp(40), dp(40)))
        fun text(value: String, size: Float, color: Int, lines: Int) = TextView(context).apply {
            text = value
            textSize = size
            setTextColor(color)
            gravity = Gravity.CENTER
            maxLines = lines
            ellipsize = TextUtils.TruncateAt.END
        }
        val title = text(agent.title, 14f, primary, 2)
        tile.addView(title, LinearLayout.LayoutParams(MATCH, 0, 1f).apply { topMargin = dp(8) })
        if (agent.pcName.isNotEmpty()) tile.addView(text(agent.pcName, 11f, muted, 1), LinearLayout.LayoutParams(MATCH, WRAP))
        val left = agent.removeAtMs?.let { ((it - System.currentTimeMillis()) / 1000).coerceAtLeast(0) }
        val status = context.getString(label(agent.state)) +
            if (left != null) " · %d:%02d".format(left / 60, left % 60) else ""
        val state = text(status, 13f, if (needsUser) primary else muted, 2)
        if (needsUser) state.setTypeface(state.typeface, Typeface.BOLD)
        tile.addView(state, LinearLayout.LayoutParams(MATCH, WRAP))
        return tile
    }

    private fun label(state: AgentState): Int = when (state) {
        AgentState.WAITING -> R.string.ai_agent_waiting
        AgentState.MAYBE_WAITING -> R.string.ai_agent_maybe_waiting
        AgentState.ERROR -> R.string.ai_agent_error
        AgentState.WORKING -> R.string.ai_agent_working
        AgentState.DONE -> R.string.ai_agent_done
    }

    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()

    private companion object {
        const val REFRESH_MS = 10_000L
        const val COLUMNS = 5
        const val TILE_DP = 150
        const val MATCH = LinearLayout.LayoutParams.MATCH_PARENT
        const val WRAP = LinearLayout.LayoutParams.WRAP_CONTENT
    }
}
