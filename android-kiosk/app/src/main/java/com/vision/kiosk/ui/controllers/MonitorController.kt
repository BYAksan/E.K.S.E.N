package com.vision.kiosk.ui.controllers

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
    private var shownKeys: List<String> = emptyList()
    private val bindings = ArrayList<ItemMonitorPcBinding>()

    /** Gece ve eko modunda zemin siyah; tema renkleri yerine kehribar kullanılır. */
    var night = false

    private fun color(attr: Int): Int = if (!night) ThemeRes.color(context, attr) else ContextCompat.getColor(
        context,
        when (attr) {
            R.attr.visionTextPrimary, R.attr.visionDanger, R.attr.visionWarning -> R.color.night_amber_primary
            R.attr.visionDividerColor, R.attr.visionBorderColor -> R.color.night_amber_track
            R.attr.visionAccent -> R.color.night_amber_primary
            else -> R.color.night_amber_secondary
        }
    )

    private fun applyColors(row: ItemMonitorPcBinding) {
        row.monitorName.setTextColor(color(R.attr.visionTextPrimary))
        row.monitorStatus.setTextColor(color(R.attr.visionTextMuted))
        row.monitorDivider.setBackgroundColor(color(R.attr.visionDividerColor))
        listOf(row.monitorCpu, row.monitorRam, row.monitorDisk, row.monitorExtra).forEach {
            it.metricLabel.setTextColor(color(R.attr.visionTextMuted))
            style(it)
        }
    }

    fun render(server: Server?, pcs: List<MonitoredPc>, use: Use) {
        val keys = listOfNotNull(server?.let { SERVER_KEY }) + pcs.map { it.deviceId }
        if (keys != shownKeys) {
            shownKeys = keys
            rows.removeAllViews()
            bindings.clear()
            repeat(keys.size) {
                val row = ItemMonitorPcBinding.inflate(LayoutInflater.from(context), rows, false)
                bindings.add(row)
                rows.addView(row.root)
            }
        }
        hint.visibility = if (keys.isEmpty()) View.VISIBLE else View.GONE

        bindings.forEach { applyColors(it) }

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
        metric(row.monitorRam, R.string.metric_ram_short, m?.let { percent(it.ramUsedMb, it.ramTotalMb) })
        metric(row.monitorDisk, R.string.metric_disk, m?.diskUsedPercent, warnAt = 90.0)
        metric(row.monitorExtra, R.string.metric_temp, m?.tempC, text = m?.let { "${it.tempC.roundToInt()}°" }, warnAt = 80.0)
        row.monitorRow.setOnClickListener { onServerClick() }
        ThemeRes.applyInteractiveForeground(row.monitorRow)
        row.monitorRow.setOnLongClickListener(null)
        row.monitorRow.isLongClickable = false
    }

    private fun bindPc(row: ItemMonitorPcBinding, pc: MonitoredPc) {
        val s = pc.stats
        row.monitorName.text = pc.name
        row.monitorStatus.text = when {
            s == null -> context.getString(R.string.monitor_no_data)
            else -> {
                val hours = s.uptimeHours.toInt()
                val up = if (hours >= 24) "${hours / 24} gündür" else "$hours saattir"
                "$up açık"
            }
        }
        metric(row.monitorCpu, R.string.metric_cpu_short, s?.cpuPercent, warnAt = 95.0)
        metric(
            row.monitorRam, R.string.metric_ram_short, s?.let { percent(it.ramUsedMb, it.ramTotalMb) },
            text = s?.let { String.format(Locale("tr", "TR"), "%.1f GB", it.ramUsedMb / 1024.0) }, warnAt = 90.0
        )
        metric(row.monitorDisk, R.string.metric_disk, s?.diskUsedPercent, warnAt = 90.0)
        val battery = s?.batteryPercent
        metric(row.monitorExtra, R.string.metric_battery, battery?.toDouble())
        if (battery != null && battery <= 15 && !s.charging) {
            row.monitorExtra.metricValue.setTextColor(color(R.attr.visionDanger))
        }
        row.root.alpha = if (s == null) 0.5f else 1f
        row.monitorRow.setOnClickListener(null)
        row.monitorRow.foreground = null
        row.monitorRow.setOnLongClickListener {
            onRemoveRequest(pc)
            true
        }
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
        warnAt: Double = Double.MAX_VALUE
    ) {
        view.metricLabel.setText(label)
        view.metricValue.text = if (value == null) "--" else text ?: "%${value.roundToInt()}"
        view.metricValue.setTextColor(
            color(if (value != null && value >= warnAt) R.attr.visionDanger else R.attr.visionTextPrimary)
        )
        view.metricGauge.setFraction(MetricGaugeMath.fraction(value ?: 0.0, 0.0, 100.0))
    }

    private companion object {
        const val SERVER_KEY = "server"
    }
}
