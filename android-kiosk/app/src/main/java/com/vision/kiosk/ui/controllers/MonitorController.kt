package com.vision.kiosk.ui.controllers

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.StateListDrawable
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import com.vision.kiosk.R
import com.vision.kiosk.databinding.ItemMonitorMetricBinding
import com.vision.kiosk.databinding.ItemMonitorPcBinding
import com.vision.kiosk.model.HostMetrics
import com.vision.kiosk.model.MonitoredPc
import com.vision.kiosk.ui.MetricGaugeMath
import com.vision.kiosk.ui.ThemeRes
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Monitör sekmesinin satır listesi: varsa sunucu, ardından eşleşmiş bilgisayarlar.
 * Satırlar yalnızca liste değişince yeniden kurulur; ölçümler yerinde güncellenir.
 */
class MonitorController(
    private val rows: LinearLayout,
    private val hint: TextView,
    private val onServerClick: () -> Unit,
    private val onRemoveRequest: (MonitoredPc) -> Unit,
    private val onUseMedia: (String, Boolean) -> Unit
) {
    /** Bağlı PC'ler ve Medya'nın şu an hangisinde olduğu. */
    data class Use(val connected: Set<String>, val mediaId: String?)

    /** [metrics] null ise adres girilmiş ama sunucuya ulaşılamıyor. */
    data class Server(val metrics: HostMetrics?, val status: String)

    private val context = rows.context
    private val renderState = RenderState()
    private val badgeCache = AlertBadgeCache<Drawable>()
    private val bindings = ArrayList<ItemMonitorPcBinding>()

    /** Gece ve eko modunda zemin siyah; tema renkleri yerine kehribar kullanılır. */
    var night = false

    private fun color(attr: Int): Int = ThemeRes.color(context, attr, night)

    private fun applyColors(row: ItemMonitorPcBinding) {
        row.monitorName.setTextColor(color(R.attr.visionTextPrimary))
        row.monitorStatus.setTextColor(color(R.attr.visionTextMuted))
        row.monitorDivider.setBackgroundColor(color(R.attr.visionDividerColor))
        row.monitorRemove.imageTintList = ColorStateList.valueOf(color(R.attr.visionTextMuted))
        listOf(row.monitorCpu, row.monitorRam, row.monitorDisk, row.monitorExtra).forEach {
            it.metricLabel.setTextColor(color(R.attr.visionTextMuted))
            style(it)
        }
    }

    fun render(server: Server?, pcs: List<MonitoredPc>, use: Use) {
        val keys = listOfNotNull(server?.let { SERVER_KEY }) + pcs.map { it.deviceId }
        val plan = renderState.plan(keys, night)
        if (plan.rowsChanged) {
            rows.removeAllViews()
            bindings.clear()
            repeat(keys.size) {
                val row = ItemMonitorPcBinding.inflate(LayoutInflater.from(context), rows, false)
                bindings.add(row)
                rows.addView(row.root)
            }
        }
        hint.visibility = if (keys.isEmpty()) View.VISIBLE else View.GONE

        if (plan.shouldApplyColors) {
            bindings.forEach { applyColors(it) }
        }

        var index = 0
        if (server != null) bindServer(bindings[index++], server)
        pcs.forEach {
            bindUse(bindings[index], it.deviceId, use)
            bindPc(bindings[index++], it)
        }
    }

    /** Sunucu görünümündeki cetvellerle aynı tema renkleri. */
    private fun style(view: ItemMonitorMetricBinding) {
        view.metricGauge.setColors(
            track = color(R.attr.visionBorderColor),
            fill = color(R.attr.visionTextPrimary),
            warnColor = color(R.attr.visionWarning),
            dangerColor = color(R.attr.visionDanger),
            tickColor = color(R.attr.visionAccent)
        )
    }

    private fun bindServer(row: ItemMonitorPcBinding, server: Server) {
        row.monitorName.setText(R.string.monitor_server)
        row.monitorStatus.text = server.status
        val m = server.metrics
        metric(row.monitorCpu, R.string.metric_cpu_short, m?.cpuPercent)
        metric(row.monitorRam, R.string.metric_ram_short, m?.let { percent(it.ramUsedMb, it.ramTotalMb) }, dangerAt = 90.0)
        metric(row.monitorDisk, R.string.metric_disk, m?.diskUsedPercent, warnAt = 80.0, dangerAt = 90.0)
        metric(
            row.monitorExtra, R.string.metric_temp, m?.tempC,
            text = m?.let { "${it.tempC.roundToInt()}°" },
            warnAt = 60.0, dangerAt = 80.0
        )
        row.monitorRow.setOnClickListener { onServerClick() }
        ThemeRes.applyInteractiveForeground(row.monitorRow)
        row.monitorRow.setOnLongClickListener(null)
        row.monitorRow.isLongClickable = false
        row.monitorRemove.visibility = View.GONE
        row.monitorRemove.setOnClickListener(null)
    }

    private fun bindPc(row: ItemMonitorPcBinding, pc: MonitoredPc) {
        val s = pc.stats
        row.monitorName.text = pc.name
        row.monitorStatus.text = when {
            !pc.homelab -> context.getString(R.string.monitor_no_homelab)
            s == null -> context.getString(R.string.monitor_no_data)
            else -> {
                val hours = s.uptimeHours.toInt()
                val up = if (hours >= 24) "${hours / 24} gündür" else "$hours saattir"
                "$up açık"
            }
        }
        metric(row.monitorCpu, R.string.metric_cpu_short, s?.cpuPercent, dangerAt = 95.0)
        metric(
            row.monitorRam, R.string.metric_ram_short, s?.let { percent(it.ramUsedMb, it.ramTotalMb) },
            text = s?.let { String.format(Locale("tr", "TR"), "%.1f GB", it.ramUsedMb / 1024.0) },
            dangerAt = 90.0
        )
        metric(row.monitorDisk, R.string.metric_disk, s?.diskUsedPercent, warnAt = 80.0, dangerAt = 90.0)
        val battery = s?.batteryPercent
        metric(
            row.monitorExtra,
            R.string.metric_battery,
            battery?.toDouble(),
            levelOverride = batteryLevel(battery, s?.charging == true)
        )
        row.root.alpha = if (s == null && pc.homelab) 0.5f else 1f
        row.monitorRow.setOnClickListener(null)
        row.monitorRow.foreground = null
        row.monitorRow.setOnLongClickListener {
            onRemoveRequest(pc)
            true
        }
        row.monitorRemove.visibility = View.VISIBLE
        row.monitorRemove.contentDescription = context.getString(R.string.monitor_remove_pc_cd_fmt, pc.name)
        row.monitorRemove.setOnClickListener { onRemoveRequest(pc) }
    }

    private fun bindUse(row: ItemMonitorPcBinding, deviceId: String, use: Use) {
        row.monitorUse.visibility = if (deviceId in use.connected) View.VISIBLE else View.GONE
        toggle(row.monitorUseMedia, deviceId == use.mediaId) { onUseMedia(deviceId, it) }
    }

    private fun toggle(view: SwitchCompat, on: Boolean, onToggle: (Boolean) -> Unit) {
        // Liste birkaç saniyede bir yeniden çizilir; görünüm yalnız renkler değişince kurulur.
        val onColor = color(R.attr.visionAccent)
        val offColor = color(R.attr.visionTextMuted)
        val knob = color(R.attr.visionBackground).takeUnless { night }
            ?: ContextCompat.getColor(context, R.color.night_root_black)
        val look = listOf(onColor, offColor, knob)
        if (view.tag != look) {
            view.tag = look
            view.trackDrawable = states(track(onColor, onColor), track(Color.TRANSPARENT, offColor))
            view.thumbDrawable = states(thumb(knob), thumb(offColor))
            // Yeni çizimler açık/kapalı durumunu kendiliğinden almaz; yoksa açık anahtar boş görünür.
            view.refreshDrawableState()
        }
        view.setTextColor(color(if (on) R.attr.visionTextPrimary else R.attr.visionTextMuted))
        view.isChecked = on
        view.setOnClickListener { onToggle(view.isChecked) }
    }

    private fun states(checked: Drawable, unchecked: Drawable) = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_checked), checked)
        addState(intArrayOf(), unchecked)
    }

    private fun track(fill: Int, line: Int) = GradientDrawable().apply {
        cornerRadius = dp(12f)
        setColor(fill)
        setStroke(dp(1.5f).toInt(), line)
        setSize(dp(44f).toInt(), dp(24f).toInt())
    }

    /** InsetDrawable kullanılmaz: SwitchCompat onun boşluğunu gölge sayıp topuzu rayın dışına taşır. */
    private fun thumb(fill: Int): Drawable {
        val dot = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(fill)
            setSize(dp(16f).toInt(), dp(16f).toInt())
        }
        val inset = dp(4f).toInt()
        return LayerDrawable(arrayOf(dot)).apply { setLayerInset(0, inset, inset, inset, inset) }
    }

    private fun dp(value: Float): Float = value * context.resources.displayMetrics.density

    private fun percent(used: Int, total: Int): Double = if (total > 0) used * 100.0 / total else 0.0

    private fun metric(
        view: ItemMonitorMetricBinding,
        label: Int,
        value: Double?,
        text: String? = null,
        warnAt: Double = Double.MAX_VALUE,
        dangerAt: Double = Double.MAX_VALUE,
        levelOverride: MetricGaugeMath.GaugeLevel? = null
    ) {
        val labelText = context.getString(label)
        view.metricLabel.text = labelText
        view.metricValue.text = if (value == null) "--" else text ?: "%${value.roundToInt()}"
        val level = levelOverride ?: metricLevel(value, warnAt, dangerAt)
        view.metricValue.setTextColor(
            color(
                when (level) {
                    MetricGaugeMath.GaugeLevel.CRITICAL -> R.attr.visionDanger
                    MetricGaugeMath.GaugeLevel.WARNING -> R.attr.visionWarning
                    MetricGaugeMath.GaugeLevel.NORMAL -> R.attr.visionTextPrimary
                }
            )
        )
        applyAlertBadge(view, level)
        view.metricGauge.contentDescription = labelText
        view.metricGauge.setThresholds(
            warnAt = if (warnAt < Double.MAX_VALUE) (warnAt / 100.0).toFloat() else -1f,
            dangerAt = if (dangerAt < Double.MAX_VALUE) (dangerAt / 100.0).toFloat() else -1f
        )
        view.metricGauge.setFraction(MetricGaugeMath.fraction(value ?: 0.0, 0.0, 100.0))
    }

    private fun applyAlertBadge(view: ItemMonitorMetricBinding, level: MetricGaugeMath.GaugeLevel) {
        val badge = view.metricAlertBadge
        val fg = when (level) {
            MetricGaugeMath.GaugeLevel.NORMAL -> 0
            MetricGaugeMath.GaugeLevel.WARNING -> color(R.attr.visionWarning)
            MetricGaugeMath.GaugeLevel.CRITICAL -> color(R.attr.visionDanger)
        }
        val nextState = BadgeState(level, fg)
        if (!badgeCache.shouldUpdate(badge.tag, nextState)) return
        badge.tag = nextState
        when (level) {
            MetricGaugeMath.GaugeLevel.NORMAL -> {
                badge.visibility = View.GONE
                badge.text = ""
                badge.background = null
            }
            MetricGaugeMath.GaugeLevel.WARNING -> {
                badge.visibility = View.VISIBLE
                badge.setText(R.string.metric_badge_warning)
                badge.setTextColor(fg)
                badge.background = badgeBackground(fg)
            }
            MetricGaugeMath.GaugeLevel.CRITICAL -> {
                badge.visibility = View.VISIBLE
                badge.setText(R.string.metric_badge_critical)
                badge.setTextColor(fg)
                badge.background = badgeBackground(fg)
            }
        }
    }

    private fun badgeBackground(strokeColor: Int): Drawable =
        badgeCache.getOrCreateDrawable(strokeColor) { color ->
            GradientDrawable().apply {
                cornerRadius = dp(4f)
                setColor(Color.TRANSPARENT)
                setStroke(dp(1f).toInt().coerceAtLeast(1), color)
            }
        }

    internal data class RenderPlan(val rowsChanged: Boolean, val shouldApplyColors: Boolean)

    internal class RenderState {
        private var shownKeys: List<String> = emptyList()
        private var appliedNight: Boolean? = null

        fun plan(keys: List<String>, night: Boolean): RenderPlan {
            val rowsChanged = keys != shownKeys
            if (rowsChanged) {
                shownKeys = keys
            }
            val shouldApplyColors = rowsChanged || night != appliedNight
            if (shouldApplyColors) {
                appliedNight = night
            }
            return RenderPlan(rowsChanged = rowsChanged, shouldApplyColors = shouldApplyColors)
        }
    }

    internal data class BadgeState(val level: MetricGaugeMath.GaugeLevel, val fg: Int)

    internal class AlertBadgeCache<D> {
        private val drawables = HashMap<Int, D>()

        fun shouldUpdate(currentTag: Any?, nextState: BadgeState): Boolean = currentTag != nextState

        fun getOrCreateDrawable(strokeColor: Int, factory: (Int) -> D): D =
            drawables.getOrPut(strokeColor) { factory(strokeColor) }
    }

    companion object {
        private const val SERVER_KEY = "server"

        internal fun batteryLevel(batteryPercent: Int?, charging: Boolean): MetricGaugeMath.GaugeLevel? =
            if (batteryPercent != null && batteryPercent <= 15 && !charging) {
                MetricGaugeMath.GaugeLevel.CRITICAL
            } else {
                null
            }

        fun metricLevel(
            value: Double?,
            warnAt: Double = Double.MAX_VALUE,
            dangerAt: Double = Double.MAX_VALUE
        ): MetricGaugeMath.GaugeLevel {
            if (value == null || value.isNaN()) return MetricGaugeMath.GaugeLevel.NORMAL
            return when {
                value >= dangerAt -> MetricGaugeMath.GaugeLevel.CRITICAL
                value >= warnAt -> MetricGaugeMath.GaugeLevel.WARNING
                else -> MetricGaugeMath.GaugeLevel.NORMAL
            }
        }
    }
}
