package com.vision.kiosk.media

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.vision.kiosk.data.VisionPrefs
import com.vision.kiosk.model.ConnectedPcInfo
import com.vision.kiosk.model.MediaCommand
import com.vision.kiosk.model.MediaDisplaySnapshot
import com.vision.kiosk.model.MonitoredPc
import com.vision.kiosk.model.PcAgent
import com.vision.kiosk.model.PcHostStats
import com.vision.kiosk.model.PcPresence
import com.vision.kiosk.model.PcFeature
import com.vision.kiosk.model.WorkNotificationItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Uygulama ömürlü (`appContext`) medya alıcı sunucusu ve NSD yöneticisi.
 * `MainActivity <-> SettingsActivity` geçişlerinde TCP `:8765` bağlantılarının
 * kopmasını ve mDNS yeniden bağlanma fırtınasını önlemek için `detach()` sonrasında
 * [STOP_DELAY_MS] (2 sn) bekler; bu süre içinde yeniden `attach()` olursa sunucu hiç durmaz.
 */
object MediaHostRuntime {

    const val STOP_DELAY_MS = 2_000L

    interface Listener {
        fun onMediaSnapshot(snapshot: MediaDisplaySnapshot) {}
        fun onConnectedPcsChanged(pcs: List<ConnectedPcInfo>) {}
        fun onWorkNotificationsChanged(items: List<WorkNotificationItem>) {}
        fun onPresenceChanged(deviceId: String, presence: PcPresence) {}
        fun onServerError(message: String) {}
        fun onLocalIpChanged(ip: String?) {}
        fun onHostStatsChanged() {}
        fun onAgentsChanged() {}
    }

    private val lock = Any()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArraySet<Listener>()
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var appContext: Context? = null
    private var pairingManager: MediaPairingManager? = null
    private var sessionSelector: MediaSessionSelector? = null
    private var server: MediaReceiverServer? = null
    private var nsdAdvertiser: MediaNsdAdvertiser? = null
    private var currentPort: Int = -1

    @Volatile
    private var localIp: String? = null

    @Volatile
    private var serverError: String? = null

    private val pendingStopRunnable = Runnable {
        if (listeners.isEmpty()) {
            stopNow()
        }
    }

    private const val HOST_STATS_FRESH_MS = 20_000L

    private val hostStats = ConcurrentHashMap<String, Pair<PcHostStats, Long>>()

    /** Ajan boş olmayan listeyi 10 sn'de bir yineler; susan bilgisayarın satırları düşer. */
    private const val AGENTS_FRESH_MS = 30_000L

    /**
     * Sunucu yeni açıldıysa bilgisayar yeniden bağlanana kadar son liste gösterilir; Ajanlar
     * sekmesi boş açılmasın. Bağlanınca gelen ilk liste (boş da olsa) bunun yerine geçer.
     */
    private const val AGENTS_RECONNECT_MS = 8_000L
    private const val AGENTS_REMEMBER_MS = 10 * 60_000L

    @Volatile
    private var serverStartedAt = 0L

    private val agents = ConcurrentHashMap<String, Pair<List<PcAgent>, Long>>()

    /** Tüm bilgisayarların etkin ajanları; beklenenler önde. Birden çok PC varsa adı da yazılır. */
    fun getAgents(): List<PcAgent> {
        val devices = synchronized(lock) { pairingManager }?.pairedDevices().orEmpty()
        val now = System.currentTimeMillis()
        return devices.flatMap { device ->
            val reconnecting = now - serverStartedAt <= AGENTS_RECONNECT_MS
            val maxAge = if (reconnecting) AGENTS_REMEMBER_MS else AGENTS_FRESH_MS
            val last = agents[device.deviceId]?.takeIf { now - it.second <= maxAge }
            val name = if (devices.size > 1) device.deviceName else ""
            last?.first.orEmpty()
                .filter { (it.removeAtMs ?: Long.MAX_VALUE) > now }
                .map { it.copy(pcName = name) }
        }.sortedBy { it.state.ordinal }
    }

    /** Eşleşmiş tüm bilgisayarlar; 20 sn'dir ölçüm gelmeyenin [MonitoredPc.stats] alanı null. */
    fun getMonitoredPcs(): List<MonitoredPc> {
        val devices = synchronized(lock) { pairingManager }?.pairedDevices().orEmpty()
        val now = System.currentTimeMillis()
        return devices.map { device ->
            val last = hostStats[device.deviceId]?.takeIf { now - it.second <= HOST_STATS_FRESH_MS }
            MonitoredPc(device.deviceId, device.deviceName, last?.first, device.homelab)
        }.sortedBy { it.name.lowercase() }
    }

    /**
     * Özelliği kaydeder ve etkilenen bağlantıları yeniden kurdurur: bağlantı kapanınca o
     * bilgisayarın bildirimleri ve toplantı durumu silinir, ajan birkaç saniyede yeni ayarla döner.
     */
    fun setPcFeature(prefs: VisionPrefs, deviceId: String, feature: PcFeature, on: Boolean) {
        val manager = synchronized(lock) { pairingManager } ?: MediaPairingManager(prefs)
        val changed = manager.setFeature(deviceId, feature, on)
        if (feature == PcFeature.HOMELAB) {
            for (id in changed) {
                hostStats.remove(id)
                agents.remove(id)
            }
            for (l in listeners) {
                l.onHostStatsChanged()
                l.onAgentsChanged()
            }
        }
        for (id in changed) synchronized(lock) { server }?.dropDevice(id)
    }

    fun isPcConnected(deviceId: String): Boolean =
        synchronized(lock) { server }?.isDeviceConnected(deviceId) == true

    fun removePc(deviceId: String) {
        synchronized(lock) { pairingManager }?.removeDevice(deviceId)
        synchronized(lock) { server }?.dropDevice(deviceId)
        hostStats.remove(deviceId)
        agents.remove(deviceId)
    }

    fun attach(context: Context, prefs: VisionPrefs, listener: Listener) {
        val ctx = context.applicationContext
        mainHandler.removeCallbacks(pendingStopRunnable)
        listeners.add(listener)

        var needsIpRefresh = false
        val snapshotToEmit: MediaDisplaySnapshot
        val pcsToEmit: List<ConnectedPcInfo>
        val notifsToEmit: List<WorkNotificationItem>
        val ipToEmit: String?
        val errToEmit: String?

        synchronized(lock) {
            appContext = ctx
            val pm = pairingManager ?: MediaPairingManager(prefs).also { pairingManager = it }
            val selector = sessionSelector ?: MediaSessionSelector().also { sessionSelector = it }
            val nsd = nsdAdvertiser ?: MediaNsdAdvertiser(ctx).also { nsdAdvertiser = it }
            val desiredPort = prefs.mediaPort

            if (server == null || server?.isRunning != true || currentPort != desiredPort) {
                startServerLocked(pm, selector, nsd, desiredPort)
                needsIpRefresh = true
            } else {
                nsd.setConnectedCount(selector.connectedCount())
                if (localIp == null) needsIpRefresh = true
            }

            snapshotToEmit = selector.snapshot()
            pcsToEmit = selector.getConnectedPcs()
            notifsToEmit = selector.getAllWorkNotifications()
            ipToEmit = localIp
            errToEmit = serverError
        }

        mainHandler.post {
            if (!listeners.contains(listener)) return@post
            listener.onMediaSnapshot(snapshotToEmit)
            listener.onConnectedPcsChanged(pcsToEmit)
            listener.onWorkNotificationsChanged(notifsToEmit)
            listener.onLocalIpChanged(ipToEmit)
            errToEmit?.let { listener.onServerError(it) }
        }
        if (needsIpRefresh) {
            refreshLocalIp()
        }
    }

    fun detach(listener: Listener) {
        listeners.remove(listener)
        if (listeners.isEmpty()) {
            mainHandler.removeCallbacks(pendingStopRunnable)
            mainHandler.postDelayed(pendingStopRunnable, STOP_DELAY_MS)
        }
    }

    fun stopNow() {
        mainHandler.removeCallbacks(pendingStopRunnable)
        val srv: MediaReceiverServer?
        val nsd: MediaNsdAdvertiser?
        synchronized(lock) {
            srv = server
            server = null
            nsd = nsdAdvertiser
            currentPort = -1
        }
        srv?.stop()
        nsd?.stop()
    }

    fun restartIfPortChanged(prefs: VisionPrefs) {
        synchronized(lock) {
            val desiredPort = prefs.mediaPort
            val pm = pairingManager ?: return
            val selector = sessionSelector ?: return
            val nsd = nsdAdvertiser ?: return
            if (server != null && server?.isRunning == true && currentPort != desiredPort) {
                startServerLocked(pm, selector, nsd, desiredPort)
            }
        }
        refreshLocalIp()
    }

    fun refreshLocalIp() {
        val nsd = synchronized(lock) { nsdAdvertiser } ?: return
        ioScope.launch {
            val ip = nsd.getLocalIpv4Address()
            if (ip != localIp) {
                localIp = ip
                mainHandler.post {
                    for (l in listeners) {
                        l.onLocalIpChanged(ip)
                    }
                }
            }
        }
    }

    fun getPairingPin(): String {
        val pm = synchronized(lock) { pairingManager } ?: return "------"
        return pm.getOrCreateActivePin().first
    }

    fun generateNewPin(): String {
        val pm = synchronized(lock) { pairingManager } ?: return "------"
        val pin = pm.generatePin()
        refreshLocalIp()
        return pin
    }

    fun getLocalIp(): String? = localIp

    fun getServerError(): String? = serverError

    fun getSnapshot(): MediaDisplaySnapshot =
        synchronized(lock) { sessionSelector?.snapshot() } ?: MediaDisplaySnapshot()

    fun getConnectedPcs(): List<ConnectedPcInfo> =
        synchronized(lock) { sessionSelector?.getConnectedPcs().orEmpty() }

    fun getAllWorkNotifications(): List<WorkNotificationItem> =
        synchronized(lock) { sessionSelector?.getAllWorkNotifications().orEmpty() }

    fun getSelectedDeviceId(): String? =
        synchronized(lock) { sessionSelector?.getSelectedDeviceId() }

    fun hasAnyMeeting(): Boolean =
        synchronized(lock) { sessionSelector?.hasAnyMeeting() == true }

    fun getActiveMeetingApp(): String =
        synchronized(lock) { sessionSelector?.getActiveMeetingApp().orEmpty() }

    fun selectPc(deviceId: String?) {
        synchronized(lock) { server }?.selectPc(deviceId)
    }

    fun sendCommand(command: MediaCommand, targetDeviceId: String? = null): Boolean =
        synchronized(lock) { server }?.sendCommand(command, targetDeviceId) == true

    fun sendSelectSource(source: String, targetDeviceId: String? = null): Boolean =
        synchronized(lock) { server }?.sendSelectSource(source, targetDeviceId) == true

    fun sendSeek(positionMs: Long, targetDeviceId: String? = null): Boolean =
        synchronized(lock) { server }?.sendSeek(positionMs, targetDeviceId) == true

    fun sendDeckExec(deviceId: String, buttonId: String): Boolean =
        synchronized(lock) { server }?.sendDeckExec(deviceId, buttonId) == true

    fun clearPairedDevices() {
        synchronized(lock) { pairingManager }?.clearPairedDevices()
    }

    fun getPairingManager(): MediaPairingManager? = synchronized(lock) { pairingManager }

    private fun startServerLocked(
        pm: MediaPairingManager,
        selector: MediaSessionSelector,
        nsd: MediaNsdAdvertiser,
        port: Int
    ) {
        serverStartedAt = System.currentTimeMillis()
        server?.stop()
        nsd.stop()
        serverError = null
        currentPort = port

        val srv = MediaReceiverServer(
            port = port,
            pairingManager = pm,
            sessionSelector = selector,
            agentZip = {
                runCatching { appContext!!.assets.open("vision_agent.zip").use { it.readBytes() } }.getOrNull()
            },
            onSnapshot = { snap ->
                mainHandler.post {
                    for (l in listeners) {
                        l.onMediaSnapshot(snap)
                    }
                }
            },
            onError = { err ->
                val msg = err.message ?: err.javaClass.simpleName
                serverError = msg
                mainHandler.post {
                    for (l in listeners) {
                        l.onServerError(msg)
                    }
                }
            },
            onWorkNotificationsChanged = { items ->
                mainHandler.post {
                    for (l in listeners) {
                        l.onWorkNotificationsChanged(items)
                    }
                }
            },
            onConnectedPcsChanged = { pcs ->
                mainHandler.post {
                    for (l in listeners) {
                        l.onConnectedPcsChanged(pcs)
                    }
                }
            },
            onHostStats = { deviceId, stats ->
                hostStats[deviceId] = stats to System.currentTimeMillis()
                mainHandler.post { for (l in listeners) l.onHostStatsChanged() }
            },
            onAgents = { deviceId, items ->
                agents[deviceId] = items to System.currentTimeMillis()
                mainHandler.post { for (l in listeners) l.onAgentsChanged() }
            },
            onPresenceChanged = { deviceId, presence ->
                mainHandler.post {
                    for (l in listeners) {
                        l.onPresenceChanged(deviceId, presence)
                    }
                }
            },
            onConnectedCountChanged = { count ->
                nsd.setConnectedCount(count)
            }
        )
        server = srv
        srv.start()
        nsd.setConnectedCount(selector.connectedCount())
        nsd.start(port)
    }
}
