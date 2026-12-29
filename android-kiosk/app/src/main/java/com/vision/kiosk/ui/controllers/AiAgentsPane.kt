package com.vision.kiosk.ui.controllers

import android.content.Context
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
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
            handler.postDelayed(this, REFRESH_MS)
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

    /** Etkin ajan yoksa liste boş kalır. */
    fun render() {
        if (!showingAgents) return
        list.removeAllViews()
        for (agent in MediaHostRuntime.getAgents()) list.addView(row(agent))
    }

    private fun row(agent: PcAgent): View {
        val needsUser = agent.state == AgentState.WAITING || agent.state == AgentState.ERROR
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(52)
        }
        fun text(value: String, size: Float, color: Int, bold: Boolean = false) = TextView(context).apply {
            text = value
            textSize = size
            setTextColor(color)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }
        val source = listOf(agent.app, agent.pcName).filter { it.isNotEmpty() }.joinToString(" · ")
        row.addView(text(source, 14f, muted), LinearLayout.LayoutParams(dp(180), WRAP))
        row.addView(text(agent.title, 18f, primary), LinearLayout.LayoutParams(0, WRAP, 1f))
        row.addView(
            text(context.getString(label(agent.state)), 15f, if (needsUser) primary else muted, needsUser),
            LinearLayout.LayoutParams(WRAP, WRAP).apply { marginStart = dp(16) }
        )
        return row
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
        const val WRAP = LinearLayout.LayoutParams.WRAP_CONTENT
    }
}
