package com.vision.kiosk.media

import com.vision.kiosk.model.PcFeature
import com.vision.kiosk.util.TabletWorkNotifications
import com.vision.kiosk.model.ConnectedPcInfo
import com.vision.kiosk.model.MediaCommand
import com.vision.kiosk.model.MediaDisplaySnapshot
import com.vision.kiosk.model.PairResult
import com.vision.kiosk.model.PairedMediaDevice
import com.vision.kiosk.model.PcAgent
import com.vision.kiosk.model.PcHostStats
import com.vision.kiosk.model.PcPresence
import com.vision.kiosk.model.WorkNotificationItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Tablet üzerindeki yerel TCP NDJSON medya alıcı sunucusu (`0.0.0.0:port`).
 *
 * Saf Kotlin + Coroutines kullanır (`android.util.Log` çağrısı içermez; JVM testlerinde çalışır).
 * - Okuma tarafı `BufferedReader.readLine()` yerine byte-düzeyinde `maxLineBytes` (`384 KB`) sınırlıdır.
 * - Yazma tarafı oturum başına `Channel` + `ioDispatcher` coroutine'i ile çalışır;
 *   [sendCommandToActive] Main thread'i bloklamaz (`NetworkOnMainThreadException` riski yoktur).
 */
class MediaReceiverServer(
    private val port: Int = MediaProtocol.DEFAULT_PORT,
    private val pairingManager: MediaPairingManager,
    private val sessionSelector: MediaSessionSelector = MediaSessionSelector(),
    private val onSnapshot: (MediaDisplaySnapshot) -> Unit = {},
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val pingIntervalMs: Long = MediaProtocol.PING_INTERVAL_MS,
    private val inactivityTimeoutMs: Long = MediaProtocol.INACTIVITY_TIMEOUT_MS,
    private val maxLineBytes: Int = MediaProtocol.MAX_LINE_BYTES,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val onError: (Throwable) -> Unit = {},
    private val onWorkNotificationsChanged: (List<WorkNotificationItem>) -> Unit = {},
    private val onConnectedPcsChanged: (List<ConnectedPcInfo>) -> Unit = {},
    private val onPresenceChanged: (deviceId: String, presence: PcPresence) -> Unit = { _, _ -> },
    private val onConnectedCountChanged: (Int) -> Unit = {},
    private val agentZip: (() -> ByteArray?)? = null,
    private val onHostStats: (deviceId: String, stats: PcHostStats) -> Unit = { _, _ -> },
    private val onAgents: (deviceId: String, agents: List<PcAgent>) -> Unit = { _, _ -> },
    private val maxConcurrentConnections: Int = 32,
    private val maxConnectionsPerIp: Int = 8,
    private val preAuthTimeoutMs: Long = 5_000L,
    private val allowLegacyPlaintextAuth: Boolean = false
) {
    private enum class AcceptDecision {
        ACCEPT,
        REJECT_LIMIT,
        STOPPING
    }

    private data class PairFailureState(
        val failures: Int,
        val cooldownUntilMs: Long,
        val lastAttemptAtMs: Long
    )

    private data class PendingAuthChallenge(
        val deviceId: String,
        val clientNonce: String,
        val serverNonce: String
    )
    private sealed class LineResult {
        data class Ok(val line: String) : LineResult()
        data object Eof : LineResult()
        data object TooLong : LineResult()
        data object Timeout : LineResult()
        data class Malformed(val detail: String) : LineResult()
    }

    private class ClientSession(
        val sessionId: Long,
        val deviceId: String,
        val deviceName: String,
        val socket: Socket,
        val sessionKey: String? = null
    ) {
        val writeLock = Any()
        val cmdSeqLock = Any()
        private var outboundCmdSeq: Long = 0L
        val outbound = Channel<String>(capacity = 32, onBufferOverflow = BufferOverflow.DROP_OLDEST)
        private val closed = AtomicBoolean(false)

        fun enqueue(line: String): Boolean {
            if (closed.get()) return false
            return outbound.trySend(line).isSuccess
        }

        fun enqueueSigned(encode: (seq: Long?, macFor: (String) -> String?) -> String): Boolean {
            if (closed.get()) return false
            return synchronized(cmdSeqLock) {
                if (closed.get()) return@synchronized false
                val key = sessionKey
                val line = if (key != null) {
                    val seq = ++outboundCmdSeq
                    encode(seq) { canonical -> MediaPairingManager.computeCommandMacHex(key, canonical) }
                } else {
                    encode(null) { null }
                }
                outbound.trySend(line).isSuccess
            }
        }

        fun closeSilently() {
            if (!closed.compareAndSet(false, true)) return
            outbound.close()
            try {
                socket.close()
            } catch (_: Throwable) {
            }
        }
    }

    private class AcceptHandle(
        val ownerId: Long,
        val configuredPort: Int,
        val scope: CoroutineScope,
        val job: Job,
        @Volatile var boundPort: Int = -1,
        @Volatile var stopping: Boolean = false,
        val socketRef: AtomicReference<ServerSocket?> = AtomicReference(null)
    ) {
        fun closeSocketIfAny() {
            val ss = socketRef.getAndSet(null) ?: return
            try {
                ss.close()
            } catch (_: Throwable) {
            }
        }
    }

    companion object {
        private const val MAX_HTTP_HEADER = 8192
        private const val MAX_HTTP_BODY = 512
        internal const val MAX_PAIR_FAILURE_ENTRIES = 256
        internal const val PAIR_FAILURE_TTL_MS = 5 * 60 * 1000L
        internal const val MAX_AUTH_FAILURE_ENTRIES = 256
        internal const val AUTH_FAILURE_TTL_MS = 5 * 60 * 1000L
        private const val READ_BUFFER_SIZE = 8192
        private const val INITIAL_LINE_BUFFER_SIZE = 2048
        private val nextInstanceId = AtomicLong(0L)
        private val registryLock = Any()
        private val activeHandles = ArrayList<AcceptHandle>()
    }

    private val instanceId = nextInstanceId.incrementAndGet()
    private val lifecycleLock = Any()
    private val sessionsLock = Any()
    private val snapshotLock = Any()
    private val pairCooldownLock = Any()
    private val authCooldownLock = Any()

    private val nextSessionId = AtomicLong(0L)
    private val activeSessions = HashMap<String, ClientSession>()
    private val openSockets = ConcurrentHashMap<Long, Socket>()
    private val openCountByIp = HashMap<String, Int>()
    private val pairFailuresByIp = HashMap<String, PairFailureState>()
    private val authFailuresByIp = HashMap<String, PairFailureState>()
    private val webSetup: MediaWebSetup? = agentZip?.let { zipSource ->
        MediaWebSetup(
            agentZip = zipSource,
            pair = { pin, id, ip -> pairWithCooldown(pin, id, "PC", ip) },
            nowMs = clockMs
        )
    }

    @Volatile
    private var running = false

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var boundPortValue: Int = -1

    @Volatile
    private var boundDeferred: CompletableDeferred<Int> = CompletableDeferred()

    private var startGeneration: Long = 0L
    private var acceptJob: Job? = null
    private var currentHandle: AcceptHandle? = null
    private var serverScope: CoroutineScope? = null
    private var snapshotSequence = 0L
    private var lastEmittedSequence = 0L

    val isRunning: Boolean
        get() = running

    fun boundPort(): Int = boundPortValue

    suspend fun awaitBoundPort(timeoutMs: Long = 5_000L): Int {
        val current = boundPortValue
        if (current > 0) return current
        val deferred = synchronized(lifecycleLock) { boundDeferred }
        return withTimeout(timeoutMs) { deferred.await() }
    }

    fun start() {
        synchronized(lifecycleLock) {
            if (running) return
            running = true
            val generation = ++startGeneration
            boundPortValue = -1
            val deferred = CompletableDeferred<Int>()
            boundDeferred = deferred
            serverSocket = null
            val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
            serverScope = scope

            var handleRef: AcceptHandle? = null
            var predecessors: List<AcceptHandle> = emptyList()
            val job = scope.launch(start = CoroutineStart.LAZY) {
                runAcceptLoop(generation, scope, deferred, handleRef!!, predecessors)
            }
            val handle = AcceptHandle(
                ownerId = instanceId,
                configuredPort = port,
                scope = scope,
                job = job
            )
            handleRef = handle
            predecessors = synchronized(registryLock) {
                val matching = activeHandles.filter { existing ->
                    existing.ownerId == instanceId ||
                        (existing.stopping && port > 0 && (
                            existing.configuredPort == port ||
                                existing.boundPort == port ||
                                (existing.configuredPort == 0 && existing.boundPort <= 0)
                            ))
                }
                activeHandles.add(handle)
                matching
            }
            acceptJob = job
            currentHandle = handle
            job.invokeOnCompletion {
                synchronized(registryLock) {
                    activeHandles.remove(handle)
                }
            }
            try {
                job.start()
            } catch (t: Throwable) {
                synchronized(registryLock) {
                    activeHandles.remove(handle)
                }
                if (currentHandle === handle) {
                    currentHandle = null
                }
                if (serverScope === scope) {
                    serverScope = null
                }
                running = false
                if (!deferred.isCompleted) {
                    deferred.completeExceptionally(t)
                }
                throw t
            }
        }
    }

    fun stop() {
        stopInternal()
    }

    private fun stopInternal(): List<Job> {
        val handlesToStop = LinkedHashSet<AcceptHandle>()
        val scopesToCancel = LinkedHashSet<CoroutineScope>()
        val socketsToClose = LinkedHashSet<ServerSocket>()
        val clientSocketsToClose: List<Socket>
        var emptySnapshot: MediaDisplaySnapshot? = null
        var clearedPcs: List<ConnectedPcInfo>? = null
        var clearedNotifs: List<WorkNotificationItem>? = null
        var seq = 0L

        synchronized(lifecycleLock) {
            val wasRunning = running
            running = false
            if (wasRunning) {
                startGeneration++
            }
            serverSocket?.let { socketsToClose.add(it) }
            serverSocket = null
            boundPortValue = -1
            if (!boundDeferred.isCompleted) {
                boundDeferred.cancel()
            }
            serverScope?.let { scopesToCancel.add(it) }
            serverScope = null

            currentHandle?.let { handlesToStop.add(it) }
            currentHandle = null

            synchronized(registryLock) {
                for (h in handlesToStop) {
                    h.stopping = true
                }
                for (existing in activeHandles) {
                    if (existing.ownerId == instanceId) {
                        existing.stopping = true
                        handlesToStop.add(existing)
                    }
                }
            }

            for (h in handlesToStop) {
                scopesToCancel.add(h.scope)
            }

            clientSocketsToClose = openSockets.values.toMutableList()
            openSockets.clear()
            openCountByIp.clear()

            synchronized(sessionsLock) {
                if (wasRunning || activeSessions.isNotEmpty()) {
                    for (session in activeSessions.values) {
                        session.outbound.close()
                    }
                    activeSessions.clear()
                    emptySnapshot = sessionSelector.clear()
                    clearedPcs = sessionSelector.getConnectedPcs()
                    clearedNotifs = sessionSelector.getAllWorkNotifications()
                    seq = ++snapshotSequence
                }
            }
        }

        for (h in handlesToStop) {
            h.closeSocketIfAny()
        }
        for (ss in socketsToClose) {
            try {
                ss.close()
            } catch (_: Throwable) {
            }
        }
        for (sock in clientSocketsToClose) {
            try {
                sock.close()
            } catch (_: Throwable) {
            }
        }
        for (scope in scopesToCancel) {
            scope.cancel()
        }
        synchronized(pairCooldownLock) {
            pairFailuresByIp.clear()
        }
        synchronized(authCooldownLock) {
            authFailuresByIp.clear()
        }
        webSetup?.clearCsrfTokens()
        emptySnapshot?.let { emitSnapshot(it, seq) }
        clearedPcs?.let {
            onConnectedPcsChanged(it)
            onConnectedCountChanged(it.size)
        }
        clearedNotifs?.let { onWorkNotificationsChanged(it) }
        return handlesToStop.map { it.job }
    }

    fun sendCommandToActive(command: MediaCommand): Boolean =
        sendCommand(command, targetDeviceId = null)

    fun sendCommand(command: MediaCommand, targetDeviceId: String? = null): Boolean =
        enqueueSignedToTargetSession(targetDeviceId) { seq, macFor ->
            val mac = seq?.let { macFor("cmd:$it:${command.action}") }
            MediaProtocol.encodeCommand(command, seq = seq, mac = mac)
        }

    fun sendSeek(positionMs: Long, targetDeviceId: String? = null): Boolean {
        val clamped = positionMs.coerceAtLeast(0L)
        return enqueueSignedToTargetSession(targetDeviceId) { seq, macFor ->
            val mac = seq?.let { macFor("cmd:$it:seek:$clamped") }
            MediaProtocol.encodeSeek(clamped, seq = seq, mac = mac)
        }
    }

    fun sendSelectSource(source: String, targetDeviceId: String? = null): Boolean =
        enqueueSignedToTargetSession(targetDeviceId) { seq, macFor ->
            val mac = seq?.let { macFor("cmd:$it:select_source:$source") }
            MediaProtocol.encodeSelectSource(source, seq = seq, mac = mac)
        }

    private fun enqueueSignedToTargetSession(
        targetDeviceId: String?,
        encode: (seq: Long?, macFor: (String) -> String?) -> String
    ): Boolean {
        val cleanTarget = targetDeviceId?.trim()?.ifEmpty { null }
        val session = synchronized(sessionsLock) {
            val key = cleanTarget ?: sessionSelector.activeSessionKey() ?: return@synchronized null
            activeSessions[key]
        } ?: return false
        return session.enqueueSigned(encode)
    }

    fun sendDeckExec(deviceId: String, buttonId: String): Boolean {
        val cleanDeviceId = deviceId.trim()
        val cleanButtonId = buttonId.trim()
        if (cleanDeviceId.isEmpty() || cleanButtonId.isEmpty()) return false
        val session = synchronized(sessionsLock) {
            activeSessions[cleanDeviceId]
        } ?: return false
        return session.enqueueSigned { seq, macFor ->
            val mac = seq?.let { macFor("deck_exec:$it:$cleanButtonId") }
            MediaProtocol.encodeDeckExec(cleanButtonId, seq = seq, mac = mac)
        }
    }

    fun selectPc(deviceId: String?) {
        var snap: MediaDisplaySnapshot? = null
        var pcs: List<ConnectedPcInfo>? = null
        var seq = 0L
        synchronized(sessionsLock) {
            snap = sessionSelector.selectPc(deviceId)
            pcs = sessionSelector.getConnectedPcs()
            seq = ++snapshotSequence
        }
        snap?.let { emitSnapshot(it, seq) }
        pcs?.let { onConnectedPcsChanged(it) }
    }

    fun getConnectedPcs(): List<ConnectedPcInfo> = sessionSelector.getConnectedPcs()

    fun getAllWorkNotifications(): List<WorkNotificationItem> = sessionSelector.getAllWorkNotifications()

    fun getSelectedDeviceId(): String? = sessionSelector.getSelectedDeviceId()

    private fun releaseOpenSocket(sessionId: Long, remoteIp: String) {
        synchronized(lifecycleLock) {
            if (openSockets.remove(sessionId) != null) {
                val remaining = (openCountByIp[remoteIp] ?: 0) - 1
                if (remaining <= 0) {
                    openCountByIp.remove(remoteIp)
                } else {
                    openCountByIp[remoteIp] = remaining
                }
            }
        }
    }

    private fun isCurrentGeneration(generation: Long, scope: CoroutineScope): Boolean =
        synchronized(lifecycleLock) {
            running && scope.isActive && generation == startGeneration
        }

    private suspend fun runAcceptLoop(
        generation: Long,
        scope: CoroutineScope,
        deferred: CompletableDeferred<Int>,
        handle: AcceptHandle,
        predecessors: List<AcceptHandle>
    ) {
        var ss: ServerSocket? = null
        var pendingError: Throwable? = null

        try {
            if (predecessors.isNotEmpty()) {
                withContext(NonCancellable) {
                    for (pre in predecessors) {
                        pre.closeSocketIfAny()
                        pre.scope.cancel()
                        pre.job.join()
                    }
                }
            }

            if (!isCurrentGeneration(generation, scope)) {
                if (!deferred.isCompleted) {
                    deferred.cancel()
                }
                return
            }

            val createdSocket = ServerSocket().apply {
                reuseAddress = true
            }
            ss = createdSocket
            handle.socketRef.set(createdSocket)

            if (!isCurrentGeneration(generation, scope)) {
                handle.closeSocketIfAny()
                ss = null
                if (!deferred.isCompleted) {
                    deferred.cancel()
                }
                return
            }

            try {
                createdSocket.bind(InetSocketAddress(InetAddress.getByName("0.0.0.0"), port))
            } catch (t: Throwable) {
                try {
                    createdSocket.close()
                } catch (_: Throwable) {
                }
                handle.socketRef.compareAndSet(createdSocket, null)
                ss = null

                val isCurrent = synchronized(lifecycleLock) {
                    if (generation == startGeneration && serverSocket == null && running) {
                        running = false
                        true
                    } else {
                        false
                    }
                }
                if (!deferred.isCompleted) {
                    if (isCurrent) {
                        deferred.completeExceptionally(t)
                    } else {
                        deferred.cancel()
                    }
                }
                if (isCurrent) {
                    pendingError = t
                }
                return
            }

            val acceptedOwnership = synchronized(lifecycleLock) {
                if (!running || !scope.isActive || generation != startGeneration) {
                    false
                } else {
                    serverSocket = createdSocket
                    boundPortValue = createdSocket.localPort
                    synchronized(registryLock) {
                        handle.boundPort = createdSocket.localPort
                    }
                    true
                }
            }
            if (!acceptedOwnership) {
                try {
                    createdSocket.close()
                } catch (_: Throwable) {
                }
                handle.socketRef.compareAndSet(createdSocket, null)
                ss = null
                if (!deferred.isCompleted) {
                    deferred.cancel()
                }
                return
            }

            deferred.complete(createdSocket.localPort)

            while (isCurrentGeneration(generation, scope)) {
                val clientSocket = try {
                    createdSocket.accept()
                } catch (e: IOException) {
                    if (isCurrentGeneration(generation, scope)) {
                        pendingError = e
                    }
                    break
                } catch (t: Throwable) {
                    if (isCurrentGeneration(generation, scope)) {
                        pendingError = t
                    }
                    break
                }

                val sessionId = nextSessionId.incrementAndGet()
                val remoteIp = clientSocket.inetAddress?.hostAddress ?: "unknown"
                val effectiveMaxConcurrent = maxConcurrentConnections.coerceAtLeast(1)
                val effectiveMaxPerIp = maxConnectionsPerIp.coerceAtLeast(1)
                val acceptDecision = synchronized(lifecycleLock) {
                    if (!running || !scope.isActive || generation != startGeneration) {
                        AcceptDecision.STOPPING
                    } else if (openSockets.size >= effectiveMaxConcurrent ||
                        (openCountByIp[remoteIp] ?: 0) >= effectiveMaxPerIp
                    ) {
                        AcceptDecision.REJECT_LIMIT
                    } else {
                        openSockets[sessionId] = clientSocket
                        openCountByIp[remoteIp] = (openCountByIp[remoteIp] ?: 0) + 1
                        AcceptDecision.ACCEPT
                    }
                }
                when (acceptDecision) {
                    AcceptDecision.STOPPING -> {
                        try {
                            clientSocket.close()
                        } catch (_: Throwable) {
                        }
                        break
                    }
                    AcceptDecision.REJECT_LIMIT -> {
                        try {
                            clientSocket.close()
                        } catch (_: Throwable) {
                        }
                        continue
                    }
                    AcceptDecision.ACCEPT -> Unit
                }

                val clientJob = try {
                    scope.launch {
                        handleClient(scope, sessionId, remoteIp, clientSocket)
                    }
                } catch (t: Throwable) {
                    releaseOpenSocket(sessionId, remoteIp)
                    try {
                        clientSocket.close()
                    } catch (_: Throwable) {
                    }
                    throw t
                }
                clientJob.invokeOnCompletion {
                    releaseOpenSocket(sessionId, remoteIp)
                    try {
                        clientSocket.close()
                    } catch (_: Throwable) {
                    }
                }
            }
        } finally {
            try {
                ss?.close()
            } catch (_: Throwable) {
            }
            handle.closeSocketIfAny()
            synchronized(lifecycleLock) {
                if (ss != null && serverSocket === ss) {
                    serverSocket = null
                    boundPortValue = -1
                    if (generation == startGeneration) {
                        running = false
                    }
                }
                if (currentHandle === handle) {
                    currentHandle = null
                }
            }
            if (!deferred.isCompleted) {
                deferred.cancel()
            }
            pendingError?.let { onError(it) }
        }
    }

    internal fun trackedPairFailureCount(): Int = synchronized(pairCooldownLock) {
        pairFailuresByIp.size
    }

    internal fun trackedAuthFailureCount(): Int = synchronized(authCooldownLock) {
        authFailuresByIp.size
    }

    private fun isAuthRateLimited(remoteIp: String): Boolean = synchronized(authCooldownLock) {
        val now = clockMs()
        pruneAuthFailuresLocked(now)
        val existing = authFailuresByIp[remoteIp] ?: return@synchronized false
        now < existing.cooldownUntilMs
    }

    private fun recordAuthFailure(remoteIp: String) = synchronized(authCooldownLock) {
        val now = clockMs()
        pruneAuthFailuresLocked(now)
        val existing = authFailuresByIp[remoteIp]
        val count = (existing?.failures ?: 0) + 1
        val cooldownMs = when {
            count >= 8 -> 30_000L
            count >= 7 -> 15_000L
            count >= 6 -> 5_000L
            count >= 5 -> 2_000L
            else -> 0L
        }
        if (remoteIp !in authFailuresByIp && authFailuresByIp.size >= MAX_AUTH_FAILURE_ENTRIES) {
            evictOldestAuthFailureLocked(now)
        }
        authFailuresByIp[remoteIp] = PairFailureState(
            failures = count,
            cooldownUntilMs = now + cooldownMs,
            lastAttemptAtMs = now
        )
    }

    private fun clearAuthFailures(remoteIp: String) = synchronized(authCooldownLock) {
        authFailuresByIp.remove(remoteIp)
    }

    private fun pruneAuthFailuresLocked(now: Long) {
        val it = authFailuresByIp.entries.iterator()
        while (it.hasNext()) {
            val state = it.next().value
            if (now >= state.cooldownUntilMs && now - state.lastAttemptAtMs >= AUTH_FAILURE_TTL_MS) {
                it.remove()
            }
        }
    }

    private fun evictOldestAuthFailureLocked(now: Long) {
        val victim = authFailuresByIp.entries
            .filter { now >= it.value.cooldownUntilMs }
            .minByOrNull { it.value.lastAttemptAtMs }
            ?: authFailuresByIp.entries.minByOrNull { it.value.lastAttemptAtMs }
        if (victim != null) {
            authFailuresByIp.remove(victim.key)
        }
    }

    internal fun pairWithCooldown(pin: String, deviceId: String, deviceName: String, remoteIp: String): PairResult {
        synchronized(pairCooldownLock) {
            val now = clockMs()
            prunePairFailuresLocked(now)
            val existingFail = pairFailuresByIp[remoteIp]
            if (existingFail != null && now < existingFail.cooldownUntilMs) {
                return PairResult.Error(MediaProtocol.ERR_INVALID_PIN)
            }
            val result = pairingManager.completePairing(pin, deviceId, deviceName)
            if (result is PairResult.Success) {
                pairFailuresByIp.remove(remoteIp)
            } else {
                val count = (existingFail?.failures ?: 0) + 1
                val cooldownMs = when {
                    count >= 6 -> 30_000L
                    count >= 5 -> 20_000L
                    count >= 4 -> 10_000L
                    count >= 3 -> 5_000L
                    else -> 0L
                }
                if (remoteIp !in pairFailuresByIp && pairFailuresByIp.size >= MAX_PAIR_FAILURE_ENTRIES) {
                    evictOldestPairFailureLocked(now)
                }
                pairFailuresByIp[remoteIp] = PairFailureState(
                    failures = count,
                    cooldownUntilMs = now + cooldownMs,
                    lastAttemptAtMs = now
                )
            }
            return result
        }
    }

    private fun prunePairFailuresLocked(now: Long) {
        val it = pairFailuresByIp.entries.iterator()
        while (it.hasNext()) {
            val state = it.next().value
            if (now >= state.cooldownUntilMs && now - state.lastAttemptAtMs >= PAIR_FAILURE_TTL_MS) {
                it.remove()
            }
        }
    }

    private fun evictOldestPairFailureLocked(now: Long) {
        val victim = pairFailuresByIp.entries
            .filter { now >= it.value.cooldownUntilMs }
            .minByOrNull { it.value.lastAttemptAtMs }
            ?: pairFailuresByIp.entries.minByOrNull { it.value.lastAttemptAtMs }
        if (victim != null) {
            pairFailuresByIp.remove(victim.key)
        }
    }

    /** İlk baytlar "GET "/"POST" ise tarayıcıdır; NDJSON satırları her zaman "{" ile başlar. */
    private fun serveIfBrowser(socket: Socket, input: BufferedInputStream, deadlineMs: Long): Boolean {
        val setup = webSetup ?: return false
        input.mark(4)
        val head = ByteArray(4)
        var read = 0
        try {
            while (read < 4) {
                val remaining = deadlineMs - clockMs()
                if (remaining <= 0L) break
                if (input.available() == 0) {
                    socket.soTimeout = minOf(remaining, 5_000L).coerceAtLeast(1L).toInt()
                }
                val n = input.read(head, read, 4 - read)
                if (n < 0) break
                read += n
            }
        } catch (_: SocketTimeoutException) {
            // Henüz veri yok (tarayıcıların boş ön bağlantısı gibi); normal döngü karar verir.
        }
        input.reset()
        val prefix = String(head, 0, read, Charsets.US_ASCII)
        if (prefix != "GET " && prefix != "POST") return false

        val header = StringBuilder()
        while (header.length < MAX_HTTP_HEADER && !header.endsWith("\r\n\r\n")) {
            val remaining = deadlineMs - clockMs()
            if (remaining <= 0L) return true
            if (input.available() == 0) {
                socket.soTimeout = minOf(remaining, 5_000L).coerceAtLeast(1L).toInt()
            }
            val c = input.read()
            if (c < 0) return true
            header.append(c.toChar())
        }
        val lines = header.toString().split("\r\n")
        val request = lines.first().split(' ')
        if (request.size < 2) return true
        val headers = HashMap<String, String>()
        for (i in 1 until lines.size) {
            val line = lines[i]
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            val name = line.substring(0, colon).trim().lowercase(Locale.US)
            val value = line.substring(colon + 1).trim()
            if (name == "cookie") {
                val prev = headers[name]
                headers[name] = if (prev == null) value else "$prev; $value"
            } else if (name !in headers) {
                headers[name] = value
            }
        }
        val length = headers["content-length"]?.toIntOrNull()?.coerceIn(0, MAX_HTTP_BODY) ?: 0
        val body = ByteArray(length)
        var got = 0
        while (got < length) {
            val remaining = deadlineMs - clockMs()
            if (remaining <= 0L) return true
            if (input.available() == 0) {
                socket.soTimeout = minOf(remaining, 5_000L).coerceAtLeast(1L).toInt()
            }
            val n = input.read(body, got, length - got)
            if (n < 0) break
            got += n
        }
        val remoteIp = socket.inetAddress?.hostAddress ?: "unknown"
        val response = setup.handle(
            method = request[0],
            path = request[1].substringBefore('?'),
            body = String(body, 0, got, Charsets.UTF_8),
            remoteIp = remoteIp,
            tabletHost = socket.localAddress?.hostAddress ?: "127.0.0.1",
            port = socket.localPort,
            headers = headers
        )
        val bytes = response.html.toByteArray(Charsets.UTF_8)
        val out = socket.getOutputStream()
        out.write(
            ("HTTP/1.1 ${response.status}\r\n" +
                "Content-Type: text/html; charset=utf-8\r\n" +
                "Content-Length: ${bytes.size}\r\n" +
                "Cache-Control: no-store\r\n" +
                "X-Frame-Options: DENY\r\n" +
                "Content-Security-Policy: frame-ancestors 'none'\r\n" +
                "X-Content-Type-Options: nosniff\r\n" +
                "Connection: close\r\n\r\n")
                .toByteArray(Charsets.US_ASCII)
        )
        out.write(bytes)
        out.flush()
        return true
    }

    private suspend fun handleClient(
        serverScope: CoroutineScope,
        sessionId: Long,
        remoteIp: String,
        socket: Socket
    ) {

        val acceptedAtMs = clockMs()
        val effectivePreAuthTimeoutMs = minOf(inactivityTimeoutMs, preAuthTimeoutMs).coerceAtLeast(1L)
        val preAuthDeadlineMs = acceptedAtMs + effectivePreAuthTimeoutMs
        val lastInboundAtMs = AtomicLong(acceptedAtMs)
        var authenticatedSession: ClientSession? = null
        var challengeIssued = false
        var pendingChallenge: PendingAuthChallenge? = null
        var writerJob: Job? = null
        var pingerJob: Job? = null

        suspend fun closeAuthenticatedBadRequest(auth: ClientSession) {
            stopWriterAndSendClose(
                socket,
                writerJob,
                auth.writeLock,
                MediaProtocol.encodeError(MediaProtocol.ERR_BAD_REQUEST)
            )
            writerJob = null
        }

        try {
            socket.tcpNoDelay = true
            socket.soTimeout = minOf(inactivityTimeoutMs, effectivePreAuthTimeoutMs, 5_000L)
                .coerceAtLeast(50L).toInt()
            val input = BufferedInputStream(socket.getInputStream(), 8192)

            val isBrowser = try {
                serveIfBrowser(socket, input, preAuthDeadlineMs)
            } catch (_: IOException) {
                true // yarım kalan tarayıcı isteği alıcıyı etkilemez
            }
            if (isBrowser) return

            val lineReader = BoundedLineReader(input)

            while (running && serverScope.isActive && !socket.isClosed) {
                val unauthDeadlineMs = if (authenticatedSession == null) {
                    preAuthDeadlineMs
                } else {
                    null
                }
                if (unauthDeadlineMs != null && clockMs() >= unauthDeadlineMs) {
                    break
                }
                when (val lineResult = readBoundedLine(serverScope, lineReader, lastInboundAtMs, unauthDeadlineMs)) {
                    is LineResult.Eof,
                    is LineResult.Timeout -> break

                    is LineResult.TooLong,
                    is LineResult.Malformed -> {
                        stopWriterAndSendClose(
                            socket,
                            writerJob,
                            authenticatedSession?.writeLock,
                            MediaProtocol.encodeError(MediaProtocol.ERR_BAD_REQUEST)
                        )
                        writerJob = null
                        break
                    }

                    is LineResult.Ok -> {
                        when (val parsed = MediaProtocol.parseLine(lineResult.line)) {
                            is MediaProtocol.ParseResult.Error -> {
                                val errorLine = MediaProtocol.encodeError(parsed.reason)
                                if (parsed.shouldCloseConnection || authenticatedSession == null) {
                                    stopWriterAndSendClose(
                                        socket,
                                        writerJob,
                                        authenticatedSession?.writeLock,
                                        errorLine
                                    )
                                    writerJob = null
                                    break
                                } else {
                                    authenticatedSession.enqueue(errorLine)
                                }
                            }

                            is MediaProtocol.ParseResult.Ok -> {
                                lastInboundAtMs.set(clockMs())
                                val msg = parsed.message
                                val currentAuth = authenticatedSession

                                when (msg) {
                                    is MediaProtocol.MediaMessage.PairRequest -> {
                                        if (currentAuth != null) {
                                            closeAuthenticatedBadRequest(currentAuth)
                                            break
                                        }
                                        val responseLine = when (
                                            val pairRes = pairWithCooldown(msg.pin, msg.deviceId, msg.deviceName, remoteIp)
                                        ) {
                                            is PairResult.Success -> MediaProtocol.encodePaired(pairRes.token)
                                            is PairResult.Error -> MediaProtocol.encodeError(pairRes.reason)
                                        }
                                        sendAndCloseDirect(socket, null, responseLine)
                                        break
                                    }

                                    is MediaProtocol.MediaMessage.AuthChallenge -> {
                                        if (currentAuth != null || challengeIssued) {
                                            stopWriterAndSendClose(
                                                socket,
                                                writerJob,
                                                currentAuth?.writeLock,
                                                MediaProtocol.encodeError(MediaProtocol.ERR_BAD_REQUEST)
                                            )
                                            writerJob = null
                                            break
                                        }
                                        val cleanClientNonce = msg.clientNonce.trim()
                                        if (cleanClientNonce.length !in MediaPairingManager.MIN_NONCE_LENGTH..MediaPairingManager.MAX_NONCE_LENGTH) {
                                            sendAndCloseDirect(
                                                socket,
                                                null,
                                                MediaProtocol.encodeError(MediaProtocol.ERR_BAD_REQUEST)
                                            )
                                            break
                                        }
                                        // Kayıtlı olmayan device_id için de tek kullanımlık sahte server_nonce dönülerek
                                        // ilk aşamada device_id numaralandırması ve HMAC oracle davranışı engellenir.
                                        val serverNonce = pairingManager.generateNonce()
                                        challengeIssued = true
                                        pendingChallenge = PendingAuthChallenge(
                                            deviceId = msg.deviceId,
                                            clientNonce = cleanClientNonce,
                                            serverNonce = serverNonce
                                        )
                                        val responseBytes = MediaProtocol
                                            .encodeAuthChallengeResp(cleanClientNonce, serverNonce)
                                            .toByteArray(Charsets.UTF_8)
                                        val out = socket.getOutputStream()
                                        out.write(responseBytes)
                                        out.flush()
                                    }

                                    is MediaProtocol.MediaMessage.AuthRequest -> {
                                        if (currentAuth != null) {
                                            closeAuthenticatedBadRequest(currentAuth)
                                            break
                                        }
                                        if (isAuthRateLimited(remoteIp)) {
                                            sendAndCloseDirect(
                                                socket,
                                                null,
                                                MediaProtocol.encodeError(MediaProtocol.ERR_UNAUTHORIZED)
                                            )
                                            break
                                        }

                                        var sessionKey: String? = null
                                        var authOkLine: String? = null
                                        val device: PairedMediaDevice? = if (msg.proof.isNotEmpty()) {
                                            val pending = pendingChallenge
                                            pendingChallenge = null
                                            if (pending == null || pending.deviceId != msg.deviceId) {
                                                null
                                            } else {
                                                val verified = pairingManager.verifyClientAuthProof(
                                                    deviceId = pending.deviceId,
                                                    clientNonce = pending.clientNonce,
                                                    serverNonce = pending.serverNonce,
                                                    proof = msg.proof
                                                )
                                                if (verified != null) {
                                                    val serverProof = pairingManager.computeServerAuthProof(
                                                        verified.deviceId,
                                                        pending.clientNonce,
                                                        pending.serverNonce
                                                    )
                                                    val derivedKey = pairingManager.deriveSessionKey(
                                                        verified.deviceId,
                                                        pending.clientNonce,
                                                        pending.serverNonce
                                                    )
                                                    if (serverProof != null && derivedKey != null) {
                                                        sessionKey = derivedKey
                                                        authOkLine = MediaProtocol.encodeAuthOk(
                                                            pending.clientNonce,
                                                            pending.serverNonce,
                                                            serverProof
                                                        )
                                                        verified
                                                    } else {
                                                        null
                                                    }
                                                } else {
                                                    null
                                                }
                                            }
                                        } else if (allowLegacyPlaintextAuth && msg.token.isNotEmpty()) {
                                            pendingChallenge = null
                                            pairingManager.verifyAuth(msg.deviceId, msg.token)
                                        } else {
                                            pendingChallenge = null
                                            null
                                        }

                                        if (device == null) {
                                            recordAuthFailure(remoteIp)
                                            sendAndCloseDirect(
                                                socket,
                                                null,
                                                MediaProtocol.encodeError(MediaProtocol.ERR_UNAUTHORIZED)
                                            )
                                            break
                                        }
                                        clearAuthFailures(remoteIp)

                                        if (authOkLine != null) {
                                            val out = socket.getOutputStream()
                                            out.write(authOkLine.toByteArray(Charsets.UTF_8))
                                            out.flush()
                                        }

                                        val effectiveName = msg.deviceName.trim().ifEmpty { device.deviceName }
                                        pairingManager.rememberName(device.deviceId, effectiveName)
                                            .forEach { dropDevice(it) }
                                        val newSession = ClientSession(
                                            sessionId = sessionId,
                                            deviceId = device.deviceId,
                                            deviceName = effectiveName,
                                            socket = socket,
                                            sessionKey = sessionKey
                                        )
                                        // Ajan bunu beklemeden iş ya da homelab verisi göndermez.
                                        if (msg.supportsRoles) {
                                            newSession.enqueue(
                                                MediaProtocol.encodeRoles(
                                                    pairingManager.hasFeature(device.deviceId, PcFeature.WORK),
                                                    pairingManager.hasFeature(device.deviceId, PcFeature.HOMELAB)
                                                )
                                            )
                                        }

                                        var evictedSession: ClientSession? = null
                                        var snap: MediaDisplaySnapshot? = null
                                        var pcs: List<ConnectedPcInfo>? = null
                                        var seq = 0L

                                        synchronized(sessionsLock) {
                                            if (running && serverScope.isActive) {
                                                evictedSession = activeSessions[device.deviceId]
                                                activeSessions[device.deviceId] = newSession
                                                snap = sessionSelector.onConnect(
                                                    device.deviceId,
                                                    device.deviceId,
                                                    effectiveName
                                                )
                                                pcs = sessionSelector.getConnectedPcs()
                                                seq = ++snapshotSequence
                                            }
                                        }

                                        evictedSession?.closeSilently()
                                        if (snap == null) {
                                            break
                                        }

                                        authenticatedSession = newSession
                                        socket.soTimeout = minOf(inactivityTimeoutMs, 5_000L).coerceAtLeast(50L).toInt()
                                        writerJob = launchWriter(serverScope, newSession)
                                        pingerJob = launchPinger(serverScope, newSession, lastInboundAtMs)
                                        emitSnapshot(snap!!, seq)
                                        pcs?.let {
                                            onConnectedPcsChanged(it)
                                            onConnectedCountChanged(it.size)
                                        }
                                    }

                                    is MediaProtocol.MediaMessage.StateUpdate -> {
                                        if (currentAuth == null) {
                                            sendAndCloseDirect(
                                                socket,
                                                null,
                                                MediaProtocol.encodeError(MediaProtocol.ERR_UNAUTHORIZED)
                                            )
                                            break
                                        }
                                        var snap: MediaDisplaySnapshot? = null
                                        var pcs: List<ConnectedPcInfo>? = null
                                        var seq = 0L
                                        synchronized(sessionsLock) {
                                            if (running && serverScope.isActive && activeSessions[currentAuth.deviceId]?.sessionId == sessionId) {
                                                snap = sessionSelector.onState(currentAuth.deviceId, msg.state)
                                                pcs = sessionSelector.getConnectedPcs()
                                                seq = ++snapshotSequence
                                            }
                                        }
                                        if (snap != null) {
                                            emitSnapshot(snap!!, seq)
                                        }
                                        pcs?.let { onConnectedPcsChanged(it) }
                                    }

                                    is MediaProtocol.MediaMessage.Ignored -> {
                                        if (currentAuth == null) {
                                            sendAndCloseDirect(
                                                socket,
                                                null,
                                                MediaProtocol.encodeError(MediaProtocol.ERR_UNAUTHORIZED)
                                            )
                                            break
                                        }
                                    }

                                    is MediaProtocol.MediaMessage.HostStatsMessage -> {
                                        if (currentAuth == null) {
                                            sendAndCloseDirect(
                                                socket,
                                                null,
                                                MediaProtocol.encodeError(MediaProtocol.ERR_UNAUTHORIZED)
                                            )
                                            break
                                        }
                                        val isCurrent = synchronized(sessionsLock) {
                                            running && serverScope.isActive && activeSessions[currentAuth.deviceId]?.sessionId == sessionId
                                        }
                                        if (isCurrent && pairingManager.hasFeature(currentAuth.deviceId, PcFeature.HOMELAB)) {
                                            onHostStats(currentAuth.deviceId, msg.stats)
                                        }
                                    }

                                    is MediaProtocol.MediaMessage.AgentsMessage -> {
                                        if (currentAuth == null) {
                                            sendAndCloseDirect(
                                                socket,
                                                null,
                                                MediaProtocol.encodeError(MediaProtocol.ERR_UNAUTHORIZED)
                                            )
                                            break
                                        }
                                        val isCurrent = synchronized(sessionsLock) {
                                            running && serverScope.isActive && activeSessions[currentAuth.deviceId]?.sessionId == sessionId
                                        }
                                        if (isCurrent && pairingManager.hasFeature(currentAuth.deviceId, PcFeature.HOMELAB)) {
                                            onAgents(currentAuth.deviceId, msg.items)
                                        }
                                    }

                                    is MediaProtocol.MediaMessage.PresenceMessage -> {
                                        if (currentAuth == null) {
                                            sendAndCloseDirect(
                                                socket,
                                                null,
                                                MediaProtocol.encodeError(MediaProtocol.ERR_UNAUTHORIZED)
                                            )
                                            break
                                        }
                                        if (!pairingManager.hasFeature(currentAuth.deviceId, PcFeature.WORK)) continue
                                        var pcs: List<ConnectedPcInfo>? = null
                                        synchronized(sessionsLock) {
                                            if (running && serverScope.isActive && activeSessions[currentAuth.deviceId]?.sessionId == sessionId) {
                                                sessionSelector.onPresence(currentAuth.deviceId, msg.presence)
                                                pcs = sessionSelector.getConnectedPcs()
                                            }
                                        }
                                        if (pcs != null) {
                                            onPresenceChanged(currentAuth.deviceId, msg.presence)
                                            onConnectedPcsChanged(pcs!!)
                                        }
                                    }

                                    is MediaProtocol.MediaMessage.TeamsUnreadMessage -> {
                                        if (currentAuth == null) {
                                            sendAndCloseDirect(
                                                socket,
                                                null,
                                                MediaProtocol.encodeError(MediaProtocol.ERR_UNAUTHORIZED)
                                            )
                                            break
                                        }
                                        if (!pairingManager.hasFeature(currentAuth.deviceId, PcFeature.WORK)) continue
                                        TabletWorkNotifications.onPcTeamsUnread(msg.read)
                                    }

                                    is MediaProtocol.MediaMessage.WorkNotificationsMessage -> {
                                        if (currentAuth == null) {
                                            sendAndCloseDirect(
                                                socket,
                                                null,
                                                MediaProtocol.encodeError(MediaProtocol.ERR_UNAUTHORIZED)
                                            )
                                            break
                                        }
                                        if (!pairingManager.hasFeature(currentAuth.deviceId, PcFeature.WORK)) continue
                                        var notifs: List<WorkNotificationItem>? = null
                                        var pcs: List<ConnectedPcInfo>? = null
                                        synchronized(sessionsLock) {
                                            if (running && serverScope.isActive && activeSessions[currentAuth.deviceId]?.sessionId == sessionId) {
                                                sessionSelector.onWorkNotifications(
                                                    currentAuth.deviceId,
                                                    msg.items
                                                )
                                                notifs = sessionSelector.getAllWorkNotifications()
                                                pcs = sessionSelector.getConnectedPcs()
                                            }
                                        }
                                        notifs?.let { onWorkNotificationsChanged(it) }
                                        pcs?.let { onConnectedPcsChanged(it) }
                                    }

                                    is MediaProtocol.MediaMessage.Ping -> {
                                        if (currentAuth == null) {
                                            sendAndCloseDirect(
                                                socket,
                                                null,
                                                MediaProtocol.encodeError(MediaProtocol.ERR_UNAUTHORIZED)
                                            )
                                            break
                                        }
                                        currentAuth.enqueue(MediaProtocol.encodePong())
                                    }

                                    is MediaProtocol.MediaMessage.Pong -> {
                                        if (currentAuth == null) {
                                            sendAndCloseDirect(
                                                socket,
                                                null,
                                                MediaProtocol.encodeError(MediaProtocol.ERR_UNAUTHORIZED)
                                            )
                                            break
                                        }
                                        // lastInboundAtMs zaten yukarıda güncellendi.
                                    }

                                    is MediaProtocol.MediaMessage.CommandMessage,
                                    is MediaProtocol.MediaMessage.SeekCommandMessage,
                                    is MediaProtocol.MediaMessage.SelectSourceMessage,
                                    is MediaProtocol.MediaMessage.DeckExecMessage,
                                    is MediaProtocol.MediaMessage.PairedResponse,
                                    is MediaProtocol.MediaMessage.AuthChallengeResp,
                                    is MediaProtocol.MediaMessage.AuthOk,
                                    is MediaProtocol.MediaMessage.ErrorMessage -> {
                                        stopWriterAndSendClose(
                                            socket,
                                            writerJob,
                                            currentAuth?.writeLock,
                                            MediaProtocol.encodeError(MediaProtocol.ERR_BAD_REQUEST)
                                        )
                                        writerJob = null
                                        break
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            if (running && serverScope.isActive && !socket.isClosed) {
                onError(t)
            }
        } finally {
            pingerJob?.cancel()
            writerJob?.cancel()
            authenticatedSession?.outbound?.close()
            releaseOpenSocket(sessionId, remoteIp)

            val auth = authenticatedSession
            if (auth != null) {
                var disconnectSnap: MediaDisplaySnapshot? = null
                var disconnectPcs: List<ConnectedPcInfo>? = null
                var disconnectNotifs: List<WorkNotificationItem>? = null
                var seq = 0L
                synchronized(sessionsLock) {
                    if (activeSessions[auth.deviceId]?.sessionId == sessionId) {
                        activeSessions.remove(auth.deviceId)
                        disconnectSnap = sessionSelector.onDisconnect(auth.deviceId)
                        disconnectPcs = sessionSelector.getConnectedPcs()
                        disconnectNotifs = sessionSelector.getAllWorkNotifications()
                        seq = ++snapshotSequence
                    }
                }
                if (disconnectSnap != null) {
                    emitSnapshot(disconnectSnap!!, seq)
                }
                disconnectPcs?.let {
                    onConnectedPcsChanged(it)
                    onConnectedCountChanged(it.size)
                }
                disconnectNotifs?.let { onWorkNotificationsChanged(it) }
            }

            try {
                socket.close()
            } catch (_: Throwable) {
            }
        }
    }

    fun isDeviceConnected(deviceId: String): Boolean =
        synchronized(sessionsLock) { activeSessions.containsKey(deviceId) }

    /** Listeden çıkarılan PC'nin açık bağlantılarını kapatır. */
    fun dropDevice(deviceId: String) {
        synchronized(sessionsLock) { activeSessions[deviceId] }?.closeSilently()
    }

    private fun launchWriter(scope: CoroutineScope, session: ClientSession): Job =
        scope.launch {
            try {
                val out = session.socket.getOutputStream()
                for (line in session.outbound) {
                    val bytes = line.toByteArray(Charsets.UTF_8)
                    synchronized(session.writeLock) {
                        out.write(bytes)
                        out.flush()
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                session.closeSilently()
            }
        }

    private fun launchPinger(
        scope: CoroutineScope,
        session: ClientSession,
        lastInboundAtMs: AtomicLong
    ): Job = scope.launch {
        val interval = pingIntervalMs.coerceAtLeast(25L)
        while (isActive && running && !session.socket.isClosed) {
            delay(interval)
            if (!isActive || !running || session.socket.isClosed) break
            if (clockMs() - lastInboundAtMs.get() >= inactivityTimeoutMs) {
                session.closeSilently()
                break
            }
            session.enqueue(MediaProtocol.encodePing())
        }
    }

    private suspend fun stopWriterAndSendClose(
        socket: Socket,
        writerJob: Job?,
        writeLock: Any?,
        line: String
    ) {
        if (writerJob != null) {
            val joined = withTimeoutOrNull(500L) {
                writerJob.cancelAndJoin()
                true
            }
            if (joined == null) {
                try {
                    socket.close()
                } catch (_: Throwable) {
                }
                return
            }
        }
        sendAndCloseDirect(socket, writeLock, line)
    }

    private fun sendAndCloseDirect(socket: Socket, writeLock: Any?, line: String) {
        try {
            val bytes = line.toByteArray(Charsets.UTF_8)
            if (writeLock != null) {
                synchronized(writeLock) {
                    val out = socket.getOutputStream()
                    out.write(bytes)
                    out.flush()
                }
            } else {
                val out = socket.getOutputStream()
                out.write(bytes)
                out.flush()
            }
            try {
                socket.shutdownOutput()
            } catch (_: Throwable) {
            }
        } catch (_: Throwable) {
        } finally {
            try {
                socket.close()
            } catch (_: Throwable) {
            }
        }
    }

    private inner class BoundedLineReader(
        private val input: BufferedInputStream
    ) {
        private val readBuf = ByteArray(READ_BUFFER_SIZE)
        private var pos = 0
        private var limit = 0
        private var lineBuf = ByteArray(minOf(INITIAL_LINE_BUFFER_SIZE, maxLineBytes).coerceAtLeast(0))
        private val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)

        fun readLine(
            serverScope: CoroutineScope,
            lastInboundAtMs: AtomicLong,
            unauthDeadlineMs: Long?
        ): LineResult {
            var lineLen = 0
            var lineStartedAtMs = -1L

            while (running && serverScope.isActive) {
                var chunkNowMs = -1L
                if (pos >= limit) {
                    val n = try {
                        input.read(readBuf)
                    } catch (_: SocketTimeoutException) {
                        val now = clockMs()
                        if (unauthDeadlineMs != null && now >= unauthDeadlineMs) {
                            return LineResult.Timeout
                        }
                        if (now - lastInboundAtMs.get() >= inactivityTimeoutMs) {
                            return LineResult.Timeout
                        }
                        if (lineLen > 0 && lineStartedAtMs >= 0L && now - lineStartedAtMs >= inactivityTimeoutMs) {
                            return LineResult.Timeout
                        }
                        continue
                    } catch (_: IOException) {
                        return LineResult.Eof
                    }

                    if (n == -1) {
                        return if (lineLen == 0) LineResult.Eof else LineResult.Malformed("Truncated frame at EOF")
                    }
                    if (n == 0) {
                        continue
                    }

                    pos = 0
                    limit = n

                    val now = clockMs()
                    chunkNowMs = now
                    if (unauthDeadlineMs != null && now >= unauthDeadlineMs) {
                        return LineResult.Timeout
                    }
                    if (lineStartedAtMs < 0L) {
                        lineStartedAtMs = now
                    }
                }

                val start = pos
                var i = start
                while (i < limit) {
                    val b = readBuf[i].toInt()
                    if (b == 0x0A) { // '\n'
                        val chunkLen = i - start
                        pos = i + 1
                        return if (lineLen == 0) {
                            decodeLine(readBuf, start, chunkLen)
                        } else {
                            lineLen = appendToLineBuf(lineLen, readBuf, start, chunkLen)
                            decodeLine(lineBuf, 0, lineLen)
                        }
                    }
                    if (b == 0x0D) { // '\r'
                        pos = i + 1
                        return LineResult.Malformed("CR not permitted in NDJSON")
                    }
                    if (lineLen + (i - start) >= maxLineBytes) {
                        pos = i + 1
                        return LineResult.TooLong
                    }
                    i++
                }

                val chunkLen = limit - start
                if (chunkLen > 0) {
                    if (lineStartedAtMs < 0L) {
                        lineStartedAtMs = clockMs()
                    }
                    lineLen = appendToLineBuf(lineLen, readBuf, start, chunkLen)
                }
                pos = limit
                if (lineLen > 0 && chunkNowMs >= 0L && chunkNowMs - lineStartedAtMs >= inactivityTimeoutMs) {
                    return LineResult.Timeout
                }
            }
            return LineResult.Eof
        }

        private fun appendToLineBuf(currentLen: Int, src: ByteArray, offset: Int, len: Int): Int {
            if (len == 0) return currentLen
            val required = currentLen + len
            if (required > lineBuf.size) {
                val doubled = if (lineBuf.size > 0) lineBuf.size * 2 else INITIAL_LINE_BUFFER_SIZE
                val newCap = maxOf(doubled, required).coerceAtMost(maxLineBytes)
                lineBuf = lineBuf.copyOf(newCap)
            }
            System.arraycopy(src, offset, lineBuf, currentLen, len)
            return required
        }

        private fun decodeLine(buf: ByteArray, offset: Int, length: Int): LineResult {
            decoder.reset()
            return try {
                val decoded = decoder.decode(ByteBuffer.wrap(buf, offset, length)).toString()
                LineResult.Ok(decoded)
            } catch (_: CharacterCodingException) {
                LineResult.Malformed("Invalid UTF-8")
            }
        }
    }

    private fun readBoundedLine(
        serverScope: CoroutineScope,
        reader: BoundedLineReader,
        lastInboundAtMs: AtomicLong,
        unauthDeadlineMs: Long?
    ): LineResult = reader.readLine(serverScope, lastInboundAtMs, unauthDeadlineMs)

    private fun emitSnapshot(snapshot: MediaDisplaySnapshot, seq: Long) {
        synchronized(snapshotLock) {
            if (seq <= lastEmittedSequence) return
            lastEmittedSequence = seq
            onSnapshot(snapshot)
        }
    }
}
