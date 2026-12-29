package com.vision.kiosk.data

import com.vision.kiosk.model.HomelabState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Periyodik `GET /api/state` yöneticisi. Sunucu kapalıyken her döngüde
 * Offline/Error alır ama döngü ölmez; sunucu açılınca bir sonraki
 * döngüde otomatik olarak Success'e geri döner (otomatik toparlanma).
 *
 * Son en fazla [MAX_CPU_SAMPLES] CPU ölçümü rolling listede tutulur
 * (UI'daki `SparklineView` bu listeyi çizer).
 */
class HomelabPoller(
    private val client: HomelabApiClient = HomelabApiClient(),
    private val scope: CoroutineScope,
    private val onState: (HomelabState) -> Unit = {},
    private val onUnavailable: (reason: String) -> Unit = {}
) {
    companion object {
        const val MAX_CPU_SAMPLES = 30
        const val RELAXED_MIN_INTERVAL_SEC = 15
        val BACKOFF_STEPS_SEC = intArrayOf(3, 6, 12, 30, 60)

        /** Failure backoff sequence: 3s -> 6s -> 12s -> 30s -> 60s. */
        fun backoffDelaySec(consecutiveFailures: Int, baseIntervalSec: Int, relaxed: Boolean = false): Int {
            if (consecutiveFailures > 0) {
                return BACKOFF_STEPS_SEC[(consecutiveFailures - 1).coerceIn(0, BACKOFF_STEPS_SEC.lastIndex)]
            }
            return if (relaxed) maxOf(baseIntervalSec, RELAXED_MIN_INTERVAL_SEC) else baseIntervalSec
        }
    }

    private val lock = Any()
    private var baseUrl: String = ""
    private var apiKey: String = ""
    private var intervalSec: Int = 3
    private var backgroundRelaxed: Boolean = false
    private var consecutiveFailures: Int = 0
    private var job: Job? = null
    private var lastState: HomelabState? = null
    private val cpuSamples = ArrayDeque<Float>()

    val isRunning: Boolean
        get() = synchronized(lock) { job?.isActive == true }

    fun currentIntervalSec(): Int = synchronized(lock) { intervalSec }

    fun consecutiveFailures(): Int = synchronized(lock) { consecutiveFailures }

    fun currentNextDelaySec(): Int = synchronized(lock) {
        backoffDelaySec(consecutiveFailures, intervalSec, backgroundRelaxed)
    }

    fun lastState(): HomelabState? = synchronized(lock) { lastState }

    /** Anlık CPU geçmişinin kopyası (en yeni ölçüm sonda). */
    fun cpuHistory(): List<Float> = synchronized(lock) { cpuSamples.toList() }

    /** Hedef sunucuyu ayarlar; döngüyü başlatmaz (refreshNow için de kullanılır). */
    fun setTarget(baseUrl: String, apiKey: String) {
        synchronized(lock) {
            if (this.baseUrl != baseUrl || this.apiKey != apiKey) {
                consecutiveFailures = 0
            }
            this.baseUrl = baseUrl
            this.apiKey = apiKey
        }
    }

    /** MagicMirror gibi arka plan modlarında sağlıklı polling aralığını en az 15s'e gevşetir. */
    fun setBackgroundRelaxed(relaxed: Boolean) {
        synchronized(lock) { backgroundRelaxed = relaxed }
    }

    /** Polling döngüsünü başlatır (varsa eskisini iptal edip yenisini kurar). */
    fun start(baseUrl: String, apiKey: String, pollIntervalSec: Int = 3) {
        synchronized(lock) {
            this.baseUrl = baseUrl
            this.apiKey = apiKey
            this.intervalSec = pollIntervalSec.coerceIn(1, 60)
            this.consecutiveFailures = 0
            job?.cancel()
            job = scope.launch {
                while (isActive) {
                    val base = synchronized(lock) { this@HomelabPoller.baseUrl }
                    if (base.isBlank()) {
                        delay(RELAXED_MIN_INTERVAL_SEC.toLong() * 1000L)
                        continue
                    }
                    pollOnce()
                    val delaySec = synchronized(lock) {
                        backoffDelaySec(consecutiveFailures, intervalSec, backgroundRelaxed)
                    }
                    delay(delaySec.toLong() * 1000L)
                }
            }
        }
    }

    fun stop() {
        synchronized(lock) {
            job?.cancel()
            job = null
        }
    }

    /** Döngü açıkken aralığı değiştirir; bir sonraki iterasyondan geçerli olur. */
    fun setPollInterval(seconds: Int) {
        synchronized(lock) { intervalSec = seconds.coerceIn(1, 60) }
    }

    /** Manuel anında yenileme: tek seferlik fetchState yapar ve backoff sayacını sıfırlar. */
    suspend fun refreshNow(): ApiResult<HomelabState> {
        synchronized(lock) { consecutiveFailures = 0 }
        return pollOnce()
    }

    private suspend fun pollOnce(): ApiResult<HomelabState> {
        val (base, key) = synchronized(lock) { baseUrl to apiKey }
        val result = client.fetchState(base, key)
        when (result) {
            is ApiResult.Success -> {
                synchronized(lock) {
                    consecutiveFailures = 0
                    lastState = result.data
                    result.data.host?.let { host ->
                        cpuSamples.addLast(host.cpuPercent.toFloat())
                        while (cpuSamples.size > MAX_CPU_SAMPLES) cpuSamples.removeFirst()
                    }
                }
                onState(result.data)
            }
            is ApiResult.Offline -> {
                synchronized(lock) {
                    consecutiveFailures = (consecutiveFailures + 1).coerceAtMost(BACKOFF_STEPS_SEC.size)
                }
                onUnavailable(result.reason)
            }
            is ApiResult.Error -> {
                synchronized(lock) {
                    consecutiveFailures = (consecutiveFailures + 1).coerceAtMost(BACKOFF_STEPS_SEC.size)
                }
                onUnavailable("HTTP ${result.code}: ${result.message}")
            }
        }
        return result
    }
}
