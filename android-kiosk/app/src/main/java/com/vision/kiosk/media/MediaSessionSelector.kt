package com.vision.kiosk.media

import com.vision.kiosk.model.ConnectedPcInfo
import com.vision.kiosk.model.MediaDisplaySnapshot
import com.vision.kiosk.model.MediaPlaybackStatus
import com.vision.kiosk.model.MediaState
import com.vision.kiosk.model.PcPresence
import com.vision.kiosk.model.WorkNotificationItem

/**
 * Çoklu PC oturum seçicisi ("Son Çalan Kazanır" + v2 manuel PC seçimi ve iş bildirimleri).
 *
 * - Manuel seçim (`selectPc(deviceId)`) aktif ve o PC bağlıysa `activeSessionKey()` ve `snapshot()`
 *   o PC'yi öncelikli gösterir.
 * - Manuel seçim yoksa (`null`/boş) veya seçili PC bağlı değilse klasik öncelik uygulanır:
 *   `PLAYING` > `PAUSED` > `STOPPED` (aynı seviyede en güncel `updatedAtMs`, eşitlikte `seq`).
 * - Delta güncellemede `artBase64` alanını `(sessionKey, artHash)` bazında korur.
 *
 * Saf Kotlin sınıfıdır (`android.*` bağımlılığı yoktur).
 */
class MediaSessionSelector(
    private val nowMs: () -> Long = { System.currentTimeMillis() }
) {
    private data class SessionEntry(
        val sessionKey: String,
        val deviceId: String,
        val deviceName: String,
        val osName: String = "",
        val capabilities: List<String> = emptyList(),
        val workNotifications: List<WorkNotificationItem> = emptyList(),
        val mediaState: MediaState? = null,
        val presence: PcPresence? = null,
        val updatedAtMs: Long = 0L,
        val seq: Long = 0L
    ) {
        fun toInfo(): ConnectedPcInfo = ConnectedPcInfo(
            deviceId = deviceId,
            deviceName = deviceName,
            osName = osName,
            capabilities = capabilities,
            workNotifications = workNotifications,
            mediaState = mediaState,
            presence = presence
        )
    }

    companion object {
        /** Kullanıcı kapattı: hiçbir bilgisayar seçili değil. */
        const val NONE = "-"
    }

    private val lock = Any()
    private val sessions = LinkedHashMap<String, SessionEntry>()
    private var selectedDeviceId: String? = null
    private var sequenceCounter = 0L

    fun onConnect(
        sessionKey: String,
        deviceId: String,
        deviceName: String,
        osName: String = "",
        capabilities: List<String> = emptyList()
    ): MediaDisplaySnapshot = synchronized(lock) {
        val existing = sessions[sessionKey]
        sessions[sessionKey] = SessionEntry(
            sessionKey = sessionKey,
            deviceId = deviceId,
            deviceName = deviceName.ifBlank { deviceId },
            osName = osName.ifBlank { existing?.osName.orEmpty() },
            capabilities = if (capabilities.isNotEmpty()) capabilities else existing?.capabilities.orEmpty(),
            workNotifications = existing?.workNotifications.orEmpty(),
            mediaState = existing?.mediaState,
            presence = existing?.presence,
            updatedAtMs = existing?.updatedAtMs ?: 0L,
            seq = existing?.seq ?: 0L
        )
        snapshotLocked()
    }

    fun onState(sessionKey: String, state: MediaState): MediaDisplaySnapshot = synchronized(lock) {
        val prev = sessions[sessionKey]
        val resolvedDeviceId = state.deviceId.ifBlank { prev?.deviceId ?: sessionKey }
        val resolvedDeviceName = state.deviceName.ifBlank { prev?.deviceName ?: resolvedDeviceId }

        val effectiveArtBase64 = when {
            state.artHash.isEmpty() -> null
            state.artBase64 != null -> state.artBase64
            prev?.mediaState?.artHash == state.artHash -> prev.mediaState.artBase64
            else -> null
        }

        val enriched = state.copy(
            artBase64 = effectiveArtBase64,
            deviceId = resolvedDeviceId,
            deviceName = resolvedDeviceName
        )

        sessions[sessionKey] = (prev ?: SessionEntry(
            sessionKey = sessionKey,
            deviceId = resolvedDeviceId,
            deviceName = resolvedDeviceName
        )).copy(
            deviceId = resolvedDeviceId,
            deviceName = resolvedDeviceName,
            mediaState = enriched,
            updatedAtMs = nowMs(),
            seq = ++sequenceCounter
        )
        snapshotLocked()
    }

    fun onPresence(
        sessionKey: String,
        presence: PcPresence
    ): MediaDisplaySnapshot = synchronized(lock) {
        val prev = sessions[sessionKey] ?: return@synchronized snapshotLocked()
        val updatedCaps = LinkedHashSet(prev.capabilities).apply {
            add("presence")
        }.toList()
        sessions[sessionKey] = prev.copy(
            capabilities = updatedCaps,
            presence = presence
        )
        snapshotLocked()
    }

    fun hasAnyMeeting(): Boolean = synchronized(lock) {
        sessions.values.any { it.presence?.inMeeting == true }
    }

    fun getActiveMeetingApp(): String = synchronized(lock) {
        sessions.values.firstOrNull { it.presence?.inMeeting == true }?.presence?.app.orEmpty()
    }

    fun onWorkNotifications(
        sessionKey: String,
        items: List<WorkNotificationItem>
    ): MediaDisplaySnapshot = synchronized(lock) {
        val prev = sessions[sessionKey] ?: return@synchronized snapshotLocked()
        val enrichedItems = items.map { item ->
            item.copy(
                deviceId = item.deviceId.ifBlank { prev.deviceId },
                deviceName = item.deviceName.ifBlank { prev.deviceName }
            )
        }
        val updatedCaps = LinkedHashSet(prev.capabilities).apply {
            if (enrichedItems.isNotEmpty()) add("work_notifications")
        }.toList()
        sessions[sessionKey] = prev.copy(
            capabilities = updatedCaps,
            workNotifications = enrichedItems
        )
        snapshotLocked()
    }

    fun selectPc(deviceId: String?): MediaDisplaySnapshot = synchronized(lock) {
        selectedDeviceId = deviceId?.trim()?.ifEmpty { null }
        snapshotLocked()
    }

    fun onDisconnect(sessionKey: String): MediaDisplaySnapshot = synchronized(lock) {
        sessions.remove(sessionKey)
        snapshotLocked()
    }

    fun clear(): MediaDisplaySnapshot = synchronized(lock) {
        sessions.clear()
        snapshotLocked()
    }

    fun connectedCount(): Int = synchronized(lock) {
        sessions.size
    }

    fun activeSessionKey(): String? = synchronized(lock) {
        selectActiveEntryLocked()?.sessionKey
    }

    /** Manuel seçili bağlı PC'nin ID'si, yoksa aktif oturum, yoksa ilk bağlı PC. */
    fun getSelectedDeviceId(): String? = synchronized(lock) {
        if (selectedDeviceId == NONE) return@synchronized NONE
        val manual = selectedDeviceId?.let { id -> sessions.values.firstOrNull { it.deviceId == id } }
        if (manual != null) return@synchronized manual.deviceId
        selectBestMediaEntryLocked()?.deviceId ?: sessions.values.firstOrNull()?.deviceId
    }

    /** Aktif manuel seçim tercihini (bağlı olmasa bile) döner. */
    fun getManualSelectedDeviceId(): String? = synchronized(lock) {
        selectedDeviceId
    }

    fun getConnectedPcs(): List<ConnectedPcInfo> = synchronized(lock) {
        sessions.values.map { it.toInfo() }
    }

    fun getConnectedPc(deviceId: String): ConnectedPcInfo? = synchronized(lock) {
        sessions.values.firstOrNull { it.deviceId == deviceId }?.toInfo()
    }

    fun getAllWorkNotifications(): List<WorkNotificationItem> = synchronized(lock) {
        val seen = HashSet<String>()
        val aggregated = ArrayList<WorkNotificationItem>()
        for (entry in sessions.values) {
            for (item in entry.workNotifications) {
                val key = "${item.deviceId}|${item.id}"
                if (seen.add(key)) {
                    aggregated.add(item)
                }
            }
        }
        aggregated
    }

    fun snapshot(): MediaDisplaySnapshot = synchronized(lock) {
        snapshotLocked()
    }

    private fun snapshotLocked(): MediaDisplaySnapshot =
        MediaDisplaySnapshot(
            activeState = selectActiveEntryLocked()?.mediaState,
            connectedCount = sessions.size
        )

    private fun selectActiveEntryLocked(): SessionEntry? {
        val manualId = selectedDeviceId
        if (manualId == NONE) return null
        if (manualId != null) {
            val manualEntry = sessions.values.firstOrNull { it.deviceId == manualId }
            if (manualEntry != null) {
                val st = manualEntry.mediaState
                return if (st != null && statusRank(st.status) > 0) manualEntry else null
            }
        }
        return selectBestMediaEntryLocked()
    }

    private fun selectBestMediaEntryLocked(): SessionEntry? {
        var best: SessionEntry? = null
        var bestRank = 0
        for (entry in sessions.values) {
            val st = entry.mediaState ?: continue
            val rank = statusRank(st.status)
            if (rank == 0) continue
            if (best == null ||
                rank > bestRank ||
                (rank == bestRank && (entry.updatedAtMs > best.updatedAtMs ||
                    (entry.updatedAtMs == best.updatedAtMs && entry.seq > best.seq)))
            ) {
                best = entry
                bestRank = rank
            }
        }
        return best
    }

    private fun statusRank(status: MediaPlaybackStatus): Int = when (status) {
        MediaPlaybackStatus.PLAYING -> 2
        MediaPlaybackStatus.PAUSED -> 1
        MediaPlaybackStatus.STOPPED -> 0
    }
}
