package com.vision.kiosk.util

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import com.vision.kiosk.model.BatteryPowerSnapshot

/**
 * Lightweight USB/battery monitor combining sticky `ACTION_BATTERY_CHANGED` events
 * with a low-overhead 5-second `BATTERY_PROPERTY_CURRENT_NOW` / `CURRENT_AVERAGE` refresh.
 */
class BatteryPowerMonitor(
    context: Context,
    private val onUpdate: (BatteryPowerSnapshot) -> Unit = {}
) {
    private val appContext = context.applicationContext
    private val batteryManager = appContext.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
    private val handler = Handler(Looper.getMainLooper())

    private var started = false
    private var lastIntent: Intent? = null
    private var latest: BatteryPowerSnapshot? = null

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent == null) return
            lastIntent = intent
            emitFromIntent(intent)
        }
    }

    private val refreshRunnable = object : Runnable {
        override fun run() {
            if (!started) return
            lastIntent?.let { emitFromIntent(it) }
            handler.postDelayed(this, REFRESH_INTERVAL_MS)
        }
    }

    fun start() {
        if (started) return
        started = true
        val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        val sticky = appContext.registerReceiver(receiver, filter)
        if (sticky != null) {
            lastIntent = sticky
            emitFromIntent(sticky)
        }
        handler.removeCallbacks(refreshRunnable)
        handler.postDelayed(refreshRunnable, REFRESH_INTERVAL_MS)
    }

    fun stop() {
        if (!started) return
        started = false
        handler.removeCallbacks(refreshRunnable)
        try {
            appContext.unregisterReceiver(receiver)
        } catch (_: IllegalArgumentException) {
            // Receiver was already unregistered.
        }
    }

    fun latestSnapshot(): BatteryPowerSnapshot? = latest

    private fun emitFromIntent(intent: Intent) {
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        val percent = if (level >= 0) ((level * 100f) / scale).toInt() else 0
        val voltageMv = intent.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0)
        val tempTenthsC = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0)
        val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)

        val currentNowUa = batteryManager
            ?.getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) ?: 0L
        val currentAvgUa = batteryManager
            ?.getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_AVERAGE) ?: currentNowUa

        val snapshot = BatteryPowerMath.computeSnapshot(
            percent = percent,
            voltageMv = voltageMv,
            rawCurrentNowUa = currentNowUa,
            rawCurrentAvgUa = currentAvgUa,
            tempTenthsC = tempTenthsC,
            plugged = plugged,
            status = status
        )
        latest = snapshot
        onUpdate(snapshot)
    }

    companion object {
        const val REFRESH_INTERVAL_MS = 5_000L
    }
}
