package com.vision.kiosk.media

import com.vision.kiosk.model.MediaCommand
import com.vision.kiosk.model.MediaDisplaySnapshot
import com.vision.kiosk.model.MediaPlaybackStatus
import com.vision.kiosk.model.PairResult
import com.vision.kiosk.model.PcAgent
import com.vision.kiosk.model.PcFeature
import com.vision.kiosk.model.PcHostStats
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.net.BindException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class MediaReceiverServerTest {

    private class MemStorage : PairedDeviceStorage {
        var json: String = "[]"
        override fun readJson(): String = json
        override fun writeJson(json: String) {
            this.json = json
        }
    }

    private lateinit var storage: MemStorage
    private lateinit var pairingManager: MediaPairingManager
    private var fakeNowMs: Long = 1_700_000_000_000L
    private var server: MediaReceiverServer? = null

    @Before
    fun setUp() {
        storage = MemStorage()
        pairingManager = MediaPairingManager(storage = storage, nowMs = { fakeNowMs })
    }

    @After
    fun tearDown() {
        server?.stop()
        server = null
    }

    private fun performMutualAuth(
        sock: Socket,
        deviceId: String,
        deviceName: String,
        token: String,
        clientNonce: String = "0123456789abcdef0123456789abcdef"
    ): Pair<BufferedReader, String> {
        val reader = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.UTF_8))
        val challenge = """{"type":"auth_challenge","device_id":"$deviceId","client_nonce":"$clientNonce","proto":3}""" + "\n"
        sock.getOutputStream().write(challenge.toByteArray(Charsets.UTF_8))
        sock.getOutputStream().flush()

        val respLine = reader.readLine()
        assertNotNull("Expected auth_challenge_resp line", respLine)
        val challengeResp = (MediaProtocol.parseLine(respLine!!) as MediaProtocol.ParseResult.Ok)
            .message as MediaProtocol.MediaMessage.AuthChallengeResp
        assertEquals(clientNonce, challengeResp.clientNonce)
        assertTrue(challengeResp.serverNonce.length >= MediaPairingManager.MIN_NONCE_LENGTH)

        val tokenHash = MediaPairingManager.sha256Hex(token)
        val clientProof = MediaPairingManager.computeClientAuthProofHex(
            tokenHash,
            deviceId,
            clientNonce,
            challengeResp.serverNonce
        )
        val auth = """{"type":"auth","device_id":"$deviceId","device_name":"$deviceName","proof":"$clientProof","proto":3}""" + "\n"
        sock.getOutputStream().write(auth.toByteArray(Charsets.UTF_8))
        sock.getOutputStream().flush()

        val okLine = reader.readLine()
        assertNotNull("Expected auth_ok line", okLine)
        val authOk = (MediaProtocol.parseLine(okLine!!) as MediaProtocol.ParseResult.Ok)
            .message as MediaProtocol.MediaMessage.AuthOk
        assertEquals(clientNonce, authOk.clientNonce)
        assertEquals(challengeResp.serverNonce, authOk.serverNonce)
        val expectedServerProof = MediaPairingManager.computeServerAuthProofHex(
            tokenHash,
            deviceId,
            clientNonce,
            challengeResp.serverNonce
        )
        assertEquals(expectedServerProof, authOk.proof)
        val sessionKey = MediaPairingManager.deriveSessionKeyHex(
            tokenHash,
            deviceId,
            clientNonce,
            challengeResp.serverNonce
        )
        return reader to sessionKey
    }

    private fun connectAndAuth(
        port: Int,
        deviceId: String,
        deviceName: String,
        token: String
    ): Pair<Socket, BufferedReader> {
        val sock = Socket("127.0.0.1", port).apply { soTimeout = 3_000 }
        val (reader, _) = performMutualAuth(sock, deviceId, deviceName, token)
        return sock to reader
    }

    private fun pairOverTcp(port: Int, pin: String, deviceId: String, deviceName: String): String {
        Socket("127.0.0.1", port).use { sock ->
            sock.soTimeout = 3_000
            val req = """{"type":"pair","pin":"$pin","device_id":"$deviceId","device_name":"$deviceName"}""" + "\n"
            sock.getOutputStream().write(req.toByteArray(Charsets.UTF_8))
            sock.getOutputStream().flush()
            val reader = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.UTF_8))
            val line = reader.readLine()
            assertNotNull("Expected paired/error response line", line)
            return line
        }
    }

    @Test
    fun pairFlow_successWrongExpiredAndSingleUse() = runBlocking {
        val srv = MediaReceiverServer(port = 0, pairingManager = pairingManager)
        server = srv
        srv.start()
        val port = srv.awaitBoundPort()

        val pin = pairingManager.generatePin()
        val wrongPin = if (pin == "000000") "111111" else "000000"

        val wrongResp = MediaProtocol.parseLine(pairOverTcp(port, wrongPin, "pc-1", "Is-PC")) as MediaProtocol.ParseResult.Ok
        assertEquals(MediaProtocol.ERR_INVALID_PIN, (wrongResp.message as MediaProtocol.MediaMessage.ErrorMessage).reason)

        val okResp = MediaProtocol.parseLine(pairOverTcp(port, pin, "pc-1", "Is-PC")) as MediaProtocol.ParseResult.Ok
        val token = (okResp.message as MediaProtocol.MediaMessage.PairedResponse).token
        assertTrue(Regex("^[0-9a-f]{64}$").matches(token))

        // Tek kullanımlık PIN tüketildi
        val reuseResp = MediaProtocol.parseLine(pairOverTcp(port, pin, "pc-2", "Ev-PC")) as MediaProtocol.ParseResult.Ok
        assertEquals(MediaProtocol.ERR_INVALID_PIN, (reuseResp.message as MediaProtocol.MediaMessage.ErrorMessage).reason)

        // Süresi dolmuş PIN
        val pin2 = pairingManager.generatePin()
        fakeNowMs += MediaPairingManager.PIN_TTL_MS
        val expResp = MediaProtocol.parseLine(pairOverTcp(port, pin2, "pc-2", "Ev-PC")) as MediaProtocol.ParseResult.Ok
        assertEquals(MediaProtocol.ERR_EXPIRED_PIN, (expResp.message as MediaProtocol.MediaMessage.ErrorMessage).reason)
    }

    @Test
    fun authGate_rejectsUnauthorizedAndPreAuthState() = runBlocking {
        val snapshots = CopyOnWriteArrayList<MediaDisplaySnapshot>()
        val srv = MediaReceiverServer(
            port = 0,
            pairingManager = pairingManager,
            onSnapshot = { snapshots.add(it) }
        )
        server = srv
        srv.start()
        val port = srv.awaitBoundPort()

        // Eşleşmemiş cihaz auth reddedilir
        Socket("127.0.0.1", port).use { sock ->
            sock.soTimeout = 3_000
            val req = """{"type":"auth","device_id":"unknown","device_name":"X","token":"${"a".repeat(64)}"}""" + "\n"
            sock.getOutputStream().write(req.toByteArray(Charsets.UTF_8))
            sock.getOutputStream().flush()
            val line = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.UTF_8)).readLine()
            val parsed = MediaProtocol.parseLine(line) as MediaProtocol.ParseResult.Ok
            assertEquals(MediaProtocol.ERR_UNAUTHORIZED, (parsed.message as MediaProtocol.MediaMessage.ErrorMessage).reason)
        }

        // Auth olmadan state gönderimi reddedilir
        Socket("127.0.0.1", port).use { sock ->
            sock.soTimeout = 3_000
            val state = """{"type":"state","status":"playing","media_kind":"music","aspect":"1:1","app":"Sp","title":"T","artist":"A","art_hash":""}""" + "\n"
            sock.getOutputStream().write(state.toByteArray(Charsets.UTF_8))
            sock.getOutputStream().flush()
            val line = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.UTF_8)).readLine()
            val parsed = MediaProtocol.parseLine(line) as MediaProtocol.ParseResult.Ok
            assertEquals(MediaProtocol.ERR_UNAUTHORIZED, (parsed.message as MediaProtocol.MediaMessage.ErrorMessage).reason)
        }

        assertTrue(snapshots.none { it.activeState != null })
        assertFalse(srv.sendCommandToActive(MediaCommand.PLAY_PAUSE))
    }

    @Test
    fun newPairing_keepsPreviousPcFullyConnected() = runBlocking {
        val playingLatch = CountDownLatch(1)
        val srv = MediaReceiverServer(
            port = 0,
            pairingManager = pairingManager,
            onSnapshot = { snap -> if (snap.activeState?.title == "Video B") playingLatch.countDown() }
        )
        server = srv
        srv.start()
        val port = srv.awaitBoundPort()

        fun pair(id: String): String {
            val pin = pairingManager.generatePin()
            val reply = MediaProtocol.parseLine(pairOverTcp(port, pin, id, id.uppercase()))
            return ((reply as MediaProtocol.ParseResult.Ok).message as MediaProtocol.MediaMessage.PairedResponse).token
        }

        val tokA = pair("pc-a")
        val (sockA, readerA) = connectAndAuth(port, "pc-a", "PC-A", tokA)
        sockA.soTimeout = 3000
        // A'nın kimlik doğrulaması işlensin; yoksa eşleşme değişimiyle yarışır.
        sockA.getOutputStream().write("{\"type\":\"ping\"}\n".toByteArray())
        assertTrue(readerA.readLine().contains("pong"))
        val tokB = pair("pc-b")

        // İkinci eşleşme PC-A'yı düşürmez; ikisi birlikte bağlı kalır.
        assertEquals("pc-a", pairingManager.verifyAuth("pc-a", tokA)?.deviceId)

        val (sockB, readerB) = connectAndAuth(port, "pc-b", "PC-B", tokB)
        sockB.getOutputStream().write(
            ("""{"type":"state","status":"playing","media_kind":"video","aspect":"16:9","app":"YouTube","title":"Video B","artist":"ChanB","art_hash":""}""" + "\n")
                .toByteArray(Charsets.UTF_8)
        )
        sockB.getOutputStream().flush()
        assertTrue(playingLatch.await(3, TimeUnit.SECONDS))
        assertEquals(listOf("pc-a", "pc-b"), srv.getConnectedPcs().map { it.deviceId }.sorted())

        // Medya bir PC'ye, bildirim odaklama öbür PC'ye gider.
        assertTrue(srv.sendCommand(MediaCommand.NEXT, "pc-b"))
        val cmdMsg = (MediaProtocol.parseLine(readerB.readLine()) as MediaProtocol.ParseResult.Ok)
            .message as MediaProtocol.MediaMessage.CommandMessage
        assertEquals(MediaCommand.NEXT, cmdMsg.action)
        assertNotNull(cmdMsg.mac)
        assertTrue(srv.sendDeckExec("pc-a", "lock"))
        assertTrue(readerA.readLine().contains("lock"))
        sockA.close()
        sockB.close()
    }

    @Test
    fun silentConnection_doesNotReportServerError() = runBlocking {
        val errors = CopyOnWriteArrayList<Throwable>()
        val srv = MediaReceiverServer(
            port = 0,
            pairingManager = pairingManager,
            inactivityTimeoutMs = 200L,
            agentZip = { byteArrayOf(1) },
            onError = { errors.add(it) }
        )
        server = srv
        srv.start()
        val port = srv.awaitBoundPort()
        java.net.Socket("127.0.0.1", port).use {
            it.soTimeout = 3000
            assertEquals(-1, it.getInputStream().read())
        }
        assertTrue(errors.toString(), errors.isEmpty())
    }

    @Test
    fun framingSecurity_rejectsOversizedLineCrLfAndOversizedArt() = runBlocking {
        val srv = MediaReceiverServer(port = 0, pairingManager = pairingManager)
        server = srv
        srv.start()
        val port = srv.awaitBoundPort()

        val pin = pairingManager.generatePin()
        val token = ((MediaProtocol.parseLine(pairOverTcp(port, pin, "pc-1", "PC-1")) as MediaProtocol.ParseResult.Ok)
            .message as MediaProtocol.MediaMessage.PairedResponse).token

        // 1) > 128 KB satır reddi (OOM olmadan)
        val (sock1, reader1) = connectAndAuth(port, "pc-1", "PC-1", token)
        sock1.use {
            val huge = ByteArray(MediaProtocol.MAX_LINE_BYTES + 64) { 'x'.code.toByte() }
            it.getOutputStream().write(huge)
            it.getOutputStream().flush()
            val errLine = reader1.readLine()
            val parsed = MediaProtocol.parseLine(errLine) as MediaProtocol.ParseResult.Ok
            assertEquals(MediaProtocol.ERR_BAD_REQUEST, (parsed.message as MediaProtocol.MediaMessage.ErrorMessage).reason)
        }

        // 2) \r\n framing reddi
        val (sock2, reader2) = connectAndAuth(port, "pc-1", "PC-1", token)
        sock2.use {
            it.getOutputStream().write("""{"type":"ping"}""".toByteArray(Charsets.UTF_8))
            it.getOutputStream().write("\r\n".toByteArray(Charsets.UTF_8))
            it.getOutputStream().flush()
            val errLine = reader2.readLine()
            val parsed = MediaProtocol.parseLine(errLine) as MediaProtocol.ParseResult.Ok
            assertEquals(MediaProtocol.ERR_BAD_REQUEST, (parsed.message as MediaProtocol.MediaMessage.ErrorMessage).reason)
        }

        // 3) art_b64 > 96 KB reddi
        val (sock3, reader3) = connectAndAuth(port, "pc-1", "PC-1", token)
        sock3.use {
            val oversizedArt = "A".repeat(MediaProtocol.MAX_ART_B64_BYTES + 1)
            val msg = """{"type":"state","status":"playing","media_kind":"music","aspect":"1:1","app":"Sp","title":"T","artist":"A","art_hash":"h","art_b64":"$oversizedArt"}""" + "\n"
            it.getOutputStream().write(msg.toByteArray(Charsets.UTF_8))
            it.getOutputStream().flush()
            val errLine = reader3.readLine()
            val parsed = MediaProtocol.parseLine(errLine) as MediaProtocol.ParseResult.Ok
            assertEquals(MediaProtocol.ERR_BAD_REQUEST, (parsed.message as MediaProtocol.MediaMessage.ErrorMessage).reason)
        }
    }

    @Test
    fun keepaliveAndInactivityTimeout_keepsPongAliveAndDropsSilentClient() = runBlocking {
        val disconnectLatch = CountDownLatch(1)
        val srv = MediaReceiverServer(
            port = 0,
            pairingManager = pairingManager,
            pingIntervalMs = 60L,
            inactivityTimeoutMs = 220L,
            onSnapshot = { snap ->
                if (snap.connectedCount == 0 && snap.activeState == null) {
                    disconnectLatch.countDown()
                }
            }
        )
        server = srv
        srv.start()
        val port = srv.awaitBoundPort()

        val pin = pairingManager.generatePin()
        val token = ((MediaProtocol.parseLine(pairOverTcp(port, pin, "pc-ka", "PC-KA")) as MediaProtocol.ParseResult.Ok)
            .message as MediaProtocol.MediaMessage.PairedResponse).token

        val (sock, reader) = connectAndAuth(port, "pc-ka", "PC-KA", token)
        sock.use { clientSock ->
            // İlk 4 ping'e pong yanıtı vererek inactivityTimeoutMs (220ms) süresini aşmasına rağmen canlı kal
            repeat(4) {
                val pingLine = reader.readLine()
                assertEquals(
                    MediaProtocol.MediaMessage.Ping,
                    (MediaProtocol.parseLine(pingLine) as MediaProtocol.ParseResult.Ok).message
                )
                clientSock.getOutputStream().write(("""{"type":"pong"}""" + "\n").toByteArray(Charsets.UTF_8))
                clientSock.getOutputStream().flush()
            }

            // Şimdi sessiz kal -> inactivityTimeoutMs sonunda sunucu bağlantıyı kapatmalı (EOF)
            var remaining = 0
            while (reader.readLine() != null) {
                remaining++
                assertTrue("Unexpectedly stayed open past inactivity timeout", remaining <= 10)
            }
        }
        assertTrue(disconnectLatch.await(2, TimeUnit.SECONDS))
    }

    @Test
    fun reconnectEviction_and_restartOnSamePort() = runBlocking {
        val srv = MediaReceiverServer(port = 0, pairingManager = pairingManager)
        server = srv
        srv.start()
        val boundPort = srv.awaitBoundPort()

        val pin = pairingManager.generatePin()
        val token = ((MediaProtocol.parseLine(pairOverTcp(port = boundPort, pin, "pc-r", "PC-R")) as MediaProtocol.ParseResult.Ok)
            .message as MediaProtocol.MediaMessage.PairedResponse).token

        val (sockOld, readerOld) = connectAndAuth(boundPort, "pc-r", "PC-R", token)
        sockOld.getOutputStream().write(
            ("""{"type":"state","status":"playing","media_kind":"music","aspect":"1:1","app":"Sp","title":"Old","artist":"Art","art_hash":""}""" + "\n")
                .toByteArray(Charsets.UTF_8)
        )
        sockOld.getOutputStream().flush()
        Thread.sleep(50)

        val (sockNew, readerNew) = connectAndAuth(boundPort, "pc-r", "PC-R", token)
        sockNew.getOutputStream().write(
            ("""{"type":"state","status":"playing","media_kind":"music","aspect":"1:1","app":"Sp","title":"Live","artist":"Art","art_hash":""}""" + "\n")
                .toByteArray(Charsets.UTF_8)
        )
        sockNew.getOutputStream().flush()
        Thread.sleep(100)

        // Eski soket kapatıldığında yeni oturum düşmemeli, komut yeni sokete ulaşmalı
        assertNull(readerOld.readLine())
        assertTrue(srv.sendCommandToActive(MediaCommand.PREVIOUS))
        val cmdLine = readerNew.readLine()
        val prevCmd = (MediaProtocol.parseLine(cmdLine) as MediaProtocol.ParseResult.Ok)
            .message as MediaProtocol.MediaMessage.CommandMessage
        assertEquals(MediaCommand.PREVIOUS, prevCmd.action)
        assertNotNull(prevCmd.mac)
        sockOld.close()
        sockNew.close()

        // Idempotent stop -> start aynı portta (TIME_WAIT'a rağmen reuseAddress=true ile)
        srv.stop()
        srv.stop()
        assertFalse(srv.isRunning)

        val srv2 = MediaReceiverServer(port = boundPort, pairingManager = pairingManager)
        server = srv2
        srv2.start()
        srv2.start()
        assertEquals(boundPort, srv2.awaitBoundPort())
        assertTrue(srv2.isRunning)
    }

    @Test
    fun selectPreferredIpv4_prefersLanWlanOverVirtualAndExcludesLinkLocal() {
        val loopback = InetAddress.getByName("127.0.0.1") as Inet4Address
        val linkLocal = InetAddress.getByName("169.254.10.20") as Inet4Address
        val ipv6 = InetAddress.getByName("fe80::1") as Inet6Address
        val vpn = InetAddress.getByName("10.8.0.2") as Inet4Address
        val wlan = InetAddress.getByName("192.168.1.42") as Inet4Address

        assertNull(
            MediaNsdAdvertiser.selectPreferredIpv4(
                listOf("lo" to loopback, "wlan0" to linkLocal, "wlan0" to ipv6)
            )
        )

        val picked = MediaNsdAdvertiser.selectPreferredIpv4(
            listOf(
                "lo" to loopback,
                "tun0" to vpn,
                "wlan0" to linkLocal,
                "wlan0" to ipv6,
                "wlan0" to wlan
            )
        )
        assertEquals("192.168.1.42", picked)
    }

    @Test
    fun rapidStartStopStart_neverProducesBindExceptionOrZombieServer() = runBlocking {
        val fixedPort = ServerSocket(0).apply { reuseAddress = true }.use { it.localPort }
        val pin = pairingManager.generatePin()
        val pairResult = pairingManager.completePairing(pin, "pc-race", "PC-Race") as PairResult.Success
        val token = pairResult.token

        val errors = CopyOnWriteArrayList<Throwable>()
        val activeStateLatch = CountDownLatch(1)
        val srv = MediaReceiverServer(
            port = fixedPort,
            pairingManager = pairingManager,
            onSnapshot = { snap ->
                if (snap.activeState?.title == "Race Track") {
                    activeStateLatch.countDown()
                }
            },
            onError = { errors.add(it) }
        )
        server = srv

        repeat(20) { idx ->
            srv.start()
            srv.stop()
            srv.start()
            if (idx < 19) {
                srv.stop()
            }
        }

        val bound = srv.awaitBoundPort(5_000L)
        assertEquals(fixedPort, bound)
        assertTrue(srv.isRunning)
        assertTrue("Expected zero BindExceptions, got: $errors", errors.none { it is BindException })
        assertTrue("Expected zero server errors, got: $errors", errors.isEmpty())

        val (sock, reader) = connectAndAuth(fixedPort, "pc-race", "PC-Race", token)
        sock.use { clientSock ->
            clientSock.getOutputStream().write(
                ("""{"type":"state","status":"playing","media_kind":"music","aspect":"1:1","app":"Spotify","title":"Race Track","artist":"Artist","art_hash":""}""" + "\n")
                    .toByteArray(Charsets.UTF_8)
            )
            clientSock.getOutputStream().flush()
            assertTrue("Server did not process state after rapid restarts", activeStateLatch.await(3, TimeUnit.SECONDS))

            assertTrue(srv.sendCommandToActive(MediaCommand.NEXT))
            val cmdLine = reader.readLine()
            assertNotNull("Expected NEXT command after rapid restarts", cmdLine)
            val parsed = MediaProtocol.parseLine(cmdLine!!) as MediaProtocol.ParseResult.Ok
            val cmdMsg = parsed.message as MediaProtocol.MediaMessage.CommandMessage
            assertEquals(MediaCommand.NEXT, cmdMsg.action)
            assertNotNull(cmdMsg.mac)
        }
        srv.stop()

        // Also verify 20 individual start->stop->start cycles where each cycle binds and serves a live client
        repeat(20) { iter ->
            val iterLatch = CountDownLatch(1)
            val iterErrors = CopyOnWriteArrayList<Throwable>()
            val iterSrv = MediaReceiverServer(
                port = fixedPort,
                pairingManager = pairingManager,
                onSnapshot = { snap ->
                    if (snap.activeState?.title == "Cycle-$iter") {
                        iterLatch.countDown()
                    }
                },
                onError = { iterErrors.add(it) }
            )
            server = iterSrv
            iterSrv.start()
            Thread.sleep(2)
            iterSrv.stop()
            iterSrv.start()

            val iterPort = iterSrv.awaitBoundPort(5_000L)
            assertEquals(fixedPort, iterPort)
            assertTrue(iterSrv.isRunning)
            assertTrue("Cycle $iter BindExceptions: $iterErrors", iterErrors.none { it is BindException })

            val (cSock, cReader) = connectAndAuth(fixedPort, "pc-race", "PC-Race", token)
            cSock.use { clientSock ->
                clientSock.getOutputStream().write(
                    ("""{"type":"state","status":"playing","media_kind":"music","aspect":"1:1","app":"Spotify","title":"Cycle-$iter","artist":"Artist","art_hash":""}""" + "\n")
                        .toByteArray(Charsets.UTF_8)
                )
                clientSock.getOutputStream().flush()
                assertTrue("Cycle $iter failed to process state", iterLatch.await(3, TimeUnit.SECONDS))
                assertTrue(iterSrv.sendCommandToActive(MediaCommand.NEXT))
                val line = cReader.readLine()
                assertNotNull("Cycle $iter missed NEXT command", line)
                val msg = (MediaProtocol.parseLine(line!!) as MediaProtocol.ParseResult.Ok)
                    .message as MediaProtocol.MediaMessage.CommandMessage
                assertEquals(MediaCommand.NEXT, msg.action)
                assertNotNull(msg.mac)
            }
            iterSrv.stop()
            assertTrue("Cycle $iter errors: $iterErrors", iterErrors.isEmpty())
        }
    }

    @Test
    fun unauthenticatedSlowlorisTrickle_disconnectsWithinInactivityTimeout() = runBlocking {
        val srv = MediaReceiverServer(
            port = 0,
            pairingManager = pairingManager,
            pingIntervalMs = 100L,
            inactivityTimeoutMs = 300L
        )
        server = srv
        srv.start()
        val port = srv.awaitBoundPort()

        Socket("127.0.0.1", port).use { sock ->
            sock.soTimeout = 2_000
            val startNs = System.nanoTime()
            val closedAtMs = AtomicLong(-1L)
            val closedLatch = CountDownLatch(1)

            val readerThread = Thread {
                try {
                    val input = sock.getInputStream()
                    while (input.read() != -1) {
                        // Drain any bytes until server closes socket
                    }
                } catch (_: IOException) {
                    // Connection reset/closed by peer
                } finally {
                    closedAtMs.compareAndSet(-1L, (System.nanoTime() - startNs) / 1_000_000L)
                    closedLatch.countDown()
                }
            }.apply {
                isDaemon = true
                start()
            }

            val out = sock.getOutputStream()
            out.write('{'.code)
            out.flush()

            for (i in 0 until 40) {
                if (closedLatch.count == 0L) break
                Thread.sleep(30L)
                try {
                    out.write(' '.code)
                    out.flush()
                } catch (_: IOException) {
                    break
                }
            }

            assertTrue("Expected server to close slowloris socket", closedLatch.await(1_500, TimeUnit.MILLISECONDS))
            readerThread.join(500L)
            val elapsedMs = closedAtMs.get()
            assertTrue("Expected disconnect around 300-600ms, actual=${elapsedMs}ms", elapsedMs in 250L..700L)
        }
    }

    @Test
    fun crossInstanceStopStart_neverProducesBindException() = runBlocking {
        val fixedPort = ServerSocket(0).apply { reuseAddress = true }.use { it.localPort }
        val pin = pairingManager.generatePin()
        val pairResult = pairingManager.completePairing(pin, "pc-cross", "PC-Cross") as PairResult.Success
        val token = pairResult.token

        val errors = CopyOnWriteArrayList<Throwable>()
        var lastServer: MediaReceiverServer? = null

        repeat(25) { iter ->
            val srv1 = MediaReceiverServer(
                port = fixedPort,
                pairingManager = pairingManager,
                onError = { errors.add(it) }
            )
            server = srv1
            srv1.start()
            assertEquals(fixedPort, srv1.awaitBoundPort(5_000L))

            if (iter % 2 == 0) {
                srv1.stop()
            } else {
                // Concurrent double-stop() right before a new instance starts on the same fixedPort
                val ready = CountDownLatch(2)
                val go = CountDownLatch(1)
                val t1 = Thread {
                    ready.countDown()
                    go.await()
                    srv1.stop()
                }
                val t2 = Thread {
                    ready.countDown()
                    go.await()
                    srv1.stop()
                }
                t1.start()
                t2.start()
                assertTrue(ready.await(2, TimeUnit.SECONDS))
                go.countDown()
                t1.join(2_000L)
                t2.join(2_000L)
            }

            val finalLatch = if (iter == 24) CountDownLatch(1) else null
            val srv2 = MediaReceiverServer(
                port = fixedPort,
                pairingManager = pairingManager,
                onSnapshot = { snap ->
                    if (snap.activeState?.title == "Cross Final") {
                        finalLatch?.countDown()
                    }
                },
                onError = { errors.add(it) }
            )
            server = srv2
            srv2.start()
            assertEquals(fixedPort, srv2.awaitBoundPort(5_000L))
            assertTrue(srv2.isRunning)

            if (iter < 24) {
                srv2.stop()
            } else {
                lastServer = srv2
                val (sock, reader) = connectAndAuth(fixedPort, "pc-cross", "PC-Cross", token)
                sock.use { clientSock ->
                    clientSock.getOutputStream().write(
                        ("""{"type":"state","status":"playing","media_kind":"music","aspect":"1:1","app":"Spotify","title":"Cross Final","artist":"Artist","art_hash":""}""" + "\n")
                            .toByteArray(Charsets.UTF_8)
                    )
                    clientSock.getOutputStream().flush()
                    assertTrue("Final cross-instance server did not process state", finalLatch!!.await(3, TimeUnit.SECONDS))
                    assertTrue(srv2.sendCommandToActive(MediaCommand.NEXT))
                    val cmdLine = reader.readLine()
                    assertNotNull("Expected NEXT command from final cross-instance server", cmdLine)
                    val parsed = MediaProtocol.parseLine(cmdLine!!) as MediaProtocol.ParseResult.Ok
                    val cmdMsg = parsed.message as MediaProtocol.MediaMessage.CommandMessage
                    assertEquals(MediaCommand.NEXT, cmdMsg.action)
                    assertNotNull(cmdMsg.mac)
                }
                srv2.stop()
            }
        }

        lastServer?.stop()
        assertTrue("Expected zero BindExceptions, got: $errors", errors.none { it is BindException })
        assertTrue("Expected zero server errors, got: $errors", errors.isEmpty())
    }

    @Test
    fun concurrentMultiThreadStartStop_neverProducesBindException() = runBlocking {
        val fixedPort = ServerSocket(0).apply { reuseAddress = true }.use { it.localPort }
        val pin = pairingManager.generatePin()
        val pairResult = pairingManager.completePairing(pin, "pc-chaos", "PC-Chaos") as PairResult.Success
        val token = pairResult.token

        // 1) 2-thread asymmetric race (10 trials x 80ms)
        repeat(10) { trial ->
            val errors = CopyOnWriteArrayList<Throwable>()
            val srv = MediaReceiverServer(
                port = fixedPort,
                pairingManager = pairingManager,
                onError = { errors.add(it) }
            )
            server = srv
            val active = AtomicBoolean(true)
            val startThread = Thread {
                while (active.get()) {
                    srv.start()
                }
            }
            val stopThread = Thread {
                while (active.get()) {
                    srv.stop()
                }
            }
            startThread.start()
            stopThread.start()
            Thread.sleep(80L)
            active.set(false)
            startThread.join(2_000L)
            stopThread.join(2_000L)

            srv.stop()
            assertTrue("2-thread trial $trial BindExceptions: $errors", errors.none { it is BindException })
        }

        // 2) 4-thread chaos hammering (10 trials x 120ms) + settled TCP round-trip
        repeat(10) { trial ->
            val errors = CopyOnWriteArrayList<Throwable>()
            val settledLatch = CountDownLatch(1)
            val srv = MediaReceiverServer(
                port = fixedPort,
                pairingManager = pairingManager,
                onSnapshot = { snap ->
                    if (snap.activeState?.title == "Chaos-$trial") {
                        settledLatch.countDown()
                    }
                },
                onError = { errors.add(it) }
            )
            server = srv
            val active = AtomicBoolean(true)
            val workers = (0 until 4).map { workerIdx ->
                Thread {
                    val rng = ThreadLocalRandom.current()
                    while (active.get()) {
                        if ((workerIdx + rng.nextInt(2)) % 2 == 0) {
                            srv.start()
                        } else {
                            srv.stop()
                        }
                    }
                }.apply { start() }
            }
            Thread.sleep(120L)
            active.set(false)
            for (w in workers) {
                w.join(2_000L)
            }

            srv.stop()
            srv.start()
            assertEquals(fixedPort, srv.awaitBoundPort(5_000L))
            assertTrue(srv.isRunning)
            assertTrue("4-thread trial $trial BindExceptions: $errors", errors.none { it is BindException })

            val (sock, reader) = connectAndAuth(fixedPort, "pc-chaos", "PC-Chaos", token)
            sock.use { clientSock ->
                clientSock.getOutputStream().write(
                    ("""{"type":"state","status":"playing","media_kind":"music","aspect":"1:1","app":"Spotify","title":"Chaos-$trial","artist":"Artist","art_hash":""}""" + "\n")
                        .toByteArray(Charsets.UTF_8)
                )
                clientSock.getOutputStream().flush()
                assertTrue("4-thread trial $trial did not process state after settling", settledLatch.await(3, TimeUnit.SECONDS))
                assertTrue(srv.sendCommandToActive(MediaCommand.NEXT))
                val cmdLine = reader.readLine()
                assertNotNull("4-thread trial $trial missed NEXT command", cmdLine)
                val parsed = MediaProtocol.parseLine(cmdLine!!) as MediaProtocol.ParseResult.Ok
                val cmdMsg = parsed.message as MediaProtocol.MediaMessage.CommandMessage
                assertEquals(MediaCommand.NEXT, cmdMsg.action)
                assertNotNull(cmdMsg.mac)
            }
            srv.stop()
            assertTrue("4-thread trial $trial errors: $errors", errors.isEmpty())
        }
    }

    @Test
    fun liveConflict_unstoppedServerStillThrowsBindException() = runBlocking {
        val fixedPort = ServerSocket(0).apply { reuseAddress = true }.use { it.localPort }
        val errors1 = CopyOnWriteArrayList<Throwable>()
        val errors2 = CopyOnWriteArrayList<Throwable>()

        val srv1 = MediaReceiverServer(
            port = fixedPort,
            pairingManager = pairingManager,
            onError = { errors1.add(it) }
        )
        server = srv1
        srv1.start()
        assertEquals(fixedPort, srv1.awaitBoundPort(5_000L))
        assertTrue(srv1.isRunning)

        val srv2 = MediaReceiverServer(
            port = fixedPort,
            pairingManager = pairingManager,
            onError = { errors2.add(it) }
        )
        try {
            srv2.start()
            try {
                srv2.awaitBoundPort(5_000L)
                fail("Expected BindException when starting srv2 on port already held by unstopped srv1")
            } catch (_: BindException) {
                // Expected
            }
            assertTrue("Expected onError to receive BindException, got: $errors2", errors2.any { it is BindException })
            assertFalse("Conflicting srv2 must not report running=true", srv2.isRunning)
            assertTrue("Unstopped srv1 must remain running", srv1.isRunning)
            assertTrue("Expected zero errors on srv1, got: $errors1", errors1.isEmpty())
        } finally {
            srv2.stop()
            srv1.stop()
        }
    }

    @Test
    fun authChallenge_provesServerIdentityAndRejectsUnknownOrDuplicate() = runBlocking {
        val srv = MediaReceiverServer(port = 0, pairingManager = pairingManager, clockMs = { fakeNowMs })
        server = srv
        srv.start()
        val port = srv.awaitBoundPort()

        val pin = pairingManager.generatePin()
        val token = ((MediaProtocol.parseLine(pairOverTcp(port, pin, "pc-auth", "Auth-PC")) as MediaProtocol.ParseResult.Ok)
            .message as MediaProtocol.MediaMessage.PairedResponse).token
        val tokenHash = MediaPairingManager.sha256Hex(token)

        // 1) Unknown device gets a uniform auth_challenge_resp (no device_id enumeration / no oracle),
        //    and is only rejected with unauthorized after submitting its proof.
        Socket("127.0.0.1", port).use { sock ->
            sock.soTimeout = 3_000
            val clientNonce = "0123456789abcdef0123456789abcdef"
            val req = """{"type":"auth_challenge","device_id":"unknown","client_nonce":"$clientNonce","proto":3}""" + "\n"
            sock.getOutputStream().write(req.toByteArray(Charsets.UTF_8))
            sock.getOutputStream().flush()
            val reader = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.UTF_8))
            val challengeResp = (MediaProtocol.parseLine(reader.readLine()) as MediaProtocol.ParseResult.Ok)
                .message as MediaProtocol.MediaMessage.AuthChallengeResp
            assertEquals(clientNonce, challengeResp.clientNonce)
            assertEquals(32, challengeResp.serverNonce.length)

            val forgedAuth = """{"type":"auth","device_id":"unknown","device_name":"X","proof":"${"0".repeat(64)}","proto":3}""" + "\n"
            sock.getOutputStream().write(forgedAuth.toByteArray(Charsets.UTF_8))
            sock.getOutputStream().flush()
            val errResp = (MediaProtocol.parseLine(reader.readLine()) as MediaProtocol.ParseResult.Ok)
                .message as MediaProtocol.MediaMessage.ErrorMessage
            assertEquals(MediaProtocol.ERR_UNAUTHORIZED, errResp.reason)
        }

        // 2) Duplicate auth_challenge before auth is rejected with bad_request,
        //    and server_nonce is unique per TCP connection.
        var firstServerNonce = ""
        Socket("127.0.0.1", port).use { sock ->
            sock.soTimeout = 3_000
            val clientNonce = "fedcba9876543210fedcba9876543210"
            val req = """{"type":"auth_challenge","device_id":"pc-auth","client_nonce":"$clientNonce","proto":3}""" + "\n"
            sock.getOutputStream().write(req.toByteArray(Charsets.UTF_8))
            sock.getOutputStream().flush()

            val reader = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.UTF_8))
            val challengeResp = (MediaProtocol.parseLine(reader.readLine()) as MediaProtocol.ParseResult.Ok)
                .message as MediaProtocol.MediaMessage.AuthChallengeResp
            assertEquals(clientNonce, challengeResp.clientNonce)
            firstServerNonce = challengeResp.serverNonce

            sock.getOutputStream().write(req.toByteArray(Charsets.UTF_8))
            sock.getOutputStream().flush()
            val dupResp = MediaProtocol.parseLine(reader.readLine()) as MediaProtocol.ParseResult.Ok
            assertEquals(MediaProtocol.ERR_BAD_REQUEST, (dupResp.message as MediaProtocol.MediaMessage.ErrorMessage).reason)
        }

        // 3) Replaying proof computed for firstServerNonce on a new connection fails with unauthorized.
        Socket("127.0.0.1", port).use { sock ->
            sock.soTimeout = 3_000
            val clientNonce = "fedcba9876543210fedcba9876543210"
            val req = """{"type":"auth_challenge","device_id":"pc-auth","client_nonce":"$clientNonce","proto":3}""" + "\n"
            sock.getOutputStream().write(req.toByteArray(Charsets.UTF_8))
            sock.getOutputStream().flush()

            val reader = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.UTF_8))
            val challengeResp = (MediaProtocol.parseLine(reader.readLine()) as MediaProtocol.ParseResult.Ok)
                .message as MediaProtocol.MediaMessage.AuthChallengeResp
            assertTrue("server_nonce must be unique per connection", challengeResp.serverNonce != firstServerNonce)

            val staleProof = MediaPairingManager.computeClientAuthProofHex(tokenHash, "pc-auth", clientNonce, firstServerNonce)
            val staleAuth = """{"type":"auth","device_id":"pc-auth","device_name":"Auth-PC","proof":"$staleProof","proto":3}""" + "\n"
            sock.getOutputStream().write(staleAuth.toByteArray(Charsets.UTF_8))
            sock.getOutputStream().flush()
            val errResp = (MediaProtocol.parseLine(reader.readLine()) as MediaProtocol.ParseResult.Ok)
                .message as MediaProtocol.MediaMessage.ErrorMessage
            assertEquals(MediaProtocol.ERR_UNAUTHORIZED, errResp.reason)
        }

        // 4) Legacy plaintext token auth is rejected by default (allowLegacyPlaintextAuth = false)
        Socket("127.0.0.1", port).use { sock ->
            sock.soTimeout = 3_000
            val legacyAuth = """{"type":"auth","device_id":"pc-auth","device_name":"Auth-PC","token":"$token"}""" + "\n"
            sock.getOutputStream().write(legacyAuth.toByteArray(Charsets.UTF_8))
            sock.getOutputStream().flush()
            val reader = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.UTF_8))
            val errResp = (MediaProtocol.parseLine(reader.readLine()) as MediaProtocol.ParseResult.Ok)
                .message as MediaProtocol.MediaMessage.ErrorMessage
            assertEquals(MediaProtocol.ERR_UNAUTHORIZED, errResp.reason)
        }

        // 5) Valid mutual handshake establishes session, verifies server_proof, and signs outbound cmd/deck_exec
        Socket("127.0.0.1", port).use { sock ->
            sock.soTimeout = 3_000
            val (reader, sessionKey) = performMutualAuth(sock, "pc-auth", "Auth-PC", token)
            val ping = """{"type":"ping"}""" + "\n"
            sock.getOutputStream().write(ping.toByteArray(Charsets.UTF_8))
            sock.getOutputStream().flush()
            val pong = MediaProtocol.parseLine(reader.readLine()) as MediaProtocol.ParseResult.Ok
            assertEquals(MediaProtocol.MediaMessage.Pong, pong.message)

            assertTrue(srv.sendCommand(MediaCommand.PLAY_PAUSE, "pc-auth"))
            val cmdMsg = (MediaProtocol.parseLine(reader.readLine()) as MediaProtocol.ParseResult.Ok)
                .message as MediaProtocol.MediaMessage.CommandMessage
            assertEquals(MediaCommand.PLAY_PAUSE, cmdMsg.action)
            assertEquals(1L, cmdMsg.seq)
            assertEquals(
                MediaPairingManager.computeCommandMacHex(sessionKey, "cmd:1:play_pause"),
                cmdMsg.mac
            )

            assertTrue(srv.sendDeckExec("pc-auth", "focus_teams"))
            val deckMsg = (MediaProtocol.parseLine(reader.readLine()) as MediaProtocol.ParseResult.Ok)
                .message as MediaProtocol.MediaMessage.DeckExecMessage
            assertEquals("focus_teams", deckMsg.buttonId)
            assertEquals(2L, deckMsg.seq)
            assertEquals(
                MediaPairingManager.computeCommandMacHex(sessionKey, "deck_exec:2:focus_teams"),
                deckMsg.mac
            )
        }
    }

    @Test
    fun authRateLimit_blocksIpAfterRepeatedFailuresAndRecoversAfterCooldown() = runBlocking {
        val srv = MediaReceiverServer(
            port = 0,
            pairingManager = pairingManager,
            clockMs = { fakeNowMs }
        )
        server = srv
        srv.start()
        val port = srv.awaitBoundPort()

        val pin = pairingManager.generatePin()
        val token = ((MediaProtocol.parseLine(pairOverTcp(port, pin, "pc-rl", "RL-PC")) as MediaProtocol.ParseResult.Ok)
            .message as MediaProtocol.MediaMessage.PairedResponse).token

        // Trigger 5 consecutive failed auth attempts from 127.0.0.1
        repeat(5) { idx ->
            Socket("127.0.0.1", port).use { sock ->
                sock.soTimeout = 3_000
                val clientNonce = "a".repeat(31) + idx.toString()
                val req = """{"type":"auth_challenge","device_id":"pc-rl","client_nonce":"$clientNonce","proto":3}""" + "\n"
                sock.getOutputStream().write(req.toByteArray(Charsets.UTF_8))
                sock.getOutputStream().flush()
                val reader = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.UTF_8))
                assertTrue(MediaProtocol.parseLine(reader.readLine()) is MediaProtocol.ParseResult.Ok)

                val badAuth = """{"type":"auth","device_id":"pc-rl","device_name":"RL-PC","proof":"${"0".repeat(64)}","proto":3}""" + "\n"
                sock.getOutputStream().write(badAuth.toByteArray(Charsets.UTF_8))
                sock.getOutputStream().flush()
                val err = (MediaProtocol.parseLine(reader.readLine()) as MediaProtocol.ParseResult.Ok)
                    .message as MediaProtocol.MediaMessage.ErrorMessage
                assertEquals(MediaProtocol.ERR_UNAUTHORIZED, err.reason)
            }
        }
        assertEquals(1, srv.trackedAuthFailureCount())

        // During cooldown, even a valid proof from the same IP is rejected
        Socket("127.0.0.1", port).use { sock ->
            sock.soTimeout = 3_000
            val clientNonce = "b".repeat(32)
            val req = """{"type":"auth_challenge","device_id":"pc-rl","client_nonce":"$clientNonce","proto":3}""" + "\n"
            sock.getOutputStream().write(req.toByteArray(Charsets.UTF_8))
            sock.getOutputStream().flush()
            val reader = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.UTF_8))
            val challengeResp = (MediaProtocol.parseLine(reader.readLine()) as MediaProtocol.ParseResult.Ok)
                .message as MediaProtocol.MediaMessage.AuthChallengeResp
            val validProof = MediaPairingManager.computeClientAuthProofHex(
                MediaPairingManager.sha256Hex(token),
                "pc-rl",
                clientNonce,
                challengeResp.serverNonce
            )
            val validAuth = """{"type":"auth","device_id":"pc-rl","device_name":"RL-PC","proof":"$validProof","proto":3}""" + "\n"
            sock.getOutputStream().write(validAuth.toByteArray(Charsets.UTF_8))
            sock.getOutputStream().flush()
            val err = (MediaProtocol.parseLine(reader.readLine()) as MediaProtocol.ParseResult.Ok)
                .message as MediaProtocol.MediaMessage.ErrorMessage
            assertEquals(MediaProtocol.ERR_UNAUTHORIZED, err.reason)
        }

        // Advance past cooldown -> valid mutual auth succeeds and clears failure tracking
        fakeNowMs += 2_500L
        val (okSock, okReader) = connectAndAuth(port, "pc-rl", "RL-PC", token)
        okSock.use {
            pingAndExpectPong(it, okReader)
        }
        assertEquals(0, srv.trackedAuthFailureCount())
    }


    @Test
    fun concurrentFailedPairRequests_cannotBypassCooldown() = runBlocking {
        val srv = MediaReceiverServer(
            port = 0,
            pairingManager = pairingManager,
            clockMs = { fakeNowMs },
            // 16 bağlantı da aynı adresten gelir; bağlantı sınırı bu testin konusu değil.
            maxConnectionsPerIp = 16
        )
        server = srv
        srv.start()
        val port = srv.awaitBoundPort()

        val activePin = pairingManager.generatePin()
        val wrongPin = if (activePin == "000000") "111111" else "000000"

        val threadCount = 16
        val ready = CountDownLatch(threadCount)
        val go = CountDownLatch(1)
        val responses = CopyOnWriteArrayList<String>()
        val workers = (0 until threadCount).map { idx ->
            Thread {
                ready.countDown()
                go.await()
                responses.add(pairOverTcp(port, wrongPin, "pc-race-$idx", "PC-$idx"))
            }.apply { start() }
        }
        assertTrue(ready.await(3, TimeUnit.SECONDS))
        go.countDown()
        for (w in workers) {
            w.join(5_000L)
        }

        assertEquals(threadCount, responses.size)
        for (line in responses) {
            val parsed = MediaProtocol.parseLine(line) as MediaProtocol.ParseResult.Ok
            assertEquals(MediaProtocol.ERR_INVALID_PIN, (parsed.message as MediaProtocol.MediaMessage.ErrorMessage).reason)
        }
        // Only the first 3 failures should reach pairingManager before the 5s cooldown blocks the rest.
        assertEquals(3, pairingManager.failedPinAttempts())
        assertEquals(activePin, pairingManager.currentPin()?.first)
    }

    @Test
    fun pairFailuresByIp_prunesExpiredBoundsCapacityAndClearsOnStop() {
        val srv = MediaReceiverServer(
            port = 0,
            pairingManager = pairingManager,
            clockMs = { fakeNowMs }
        )
        server = srv
        val activePin = pairingManager.generatePin()
        val wrongPin = if (activePin == "000000") "111111" else "000000"

        // Exceed MAX_PAIR_FAILURE_ENTRIES with distinct IPs
        for (i in 0 until MediaReceiverServer.MAX_PAIR_FAILURE_ENTRIES + 40) {
            srv.pairWithCooldown(wrongPin, "dev-$i", "PC-$i", "10.0.${i / 256}.${i % 256}")
        }
        assertEquals(MediaReceiverServer.MAX_PAIR_FAILURE_ENTRIES, srv.trackedPairFailureCount())

        // Advancing past PAIR_FAILURE_TTL_MS prunes all stale entries on next call
        fakeNowMs += MediaReceiverServer.PAIR_FAILURE_TTL_MS
        srv.pairWithCooldown(wrongPin, "dev-fresh", "PC-Fresh", "10.99.0.1")
        assertEquals(1, srv.trackedPairFailureCount())

        // stop() clears all tracked entries
        srv.stop()
        assertEquals(0, srv.trackedPairFailureCount())
    }

    @Test
    fun webSetup_enforcesSecurityHeadersCsrfAndOriginOverTcp() = runBlocking {
        val srv = MediaReceiverServer(
            port = 0,
            pairingManager = pairingManager,
            clockMs = { fakeNowMs },
            agentZip = { byteArrayOf(1, 2, 3) }
        )
        server = srv
        srv.start()
        val port = srv.awaitBoundPort()

        fun httpRequest(raw: String): String {
            Socket("127.0.0.1", port).use { sock ->
                sock.soTimeout = 3_000
                sock.getOutputStream().write(raw.toByteArray(Charsets.UTF_8))
                sock.getOutputStream().flush()
                return sock.getInputStream().readBytes().toString(Charsets.UTF_8)
            }
        }

        val pin = pairingManager.generatePin()
        val wrongPin = if (pin == "000000") "111111" else "000000"

        // 1) GET / returns security headers and hidden CSRF token
        val getResp = httpRequest("GET / HTTP/1.1\r\nHost: 127.0.0.1:$port\r\nConnection: close\r\n\r\n")
        assertTrue(getResp.startsWith("HTTP/1.1 200 OK\r\n"))
        assertTrue(getResp.contains("X-Frame-Options: DENY\r\n"))
        assertTrue(getResp.contains("Content-Security-Policy: frame-ancestors 'none'\r\n"))
        assertTrue(getResp.contains("X-Content-Type-Options: nosniff\r\n"))
        val csrfMatch = Regex("""<input type="hidden" name="csrf" value="([0-9a-f]{64})">""").find(getResp)
        assertNotNull("Expected CSRF token in GET / HTML", csrfMatch)
        val csrfToken = csrfMatch!!.groupValues[1]

        // 2) Cross-origin POST /bagla is rejected with 403 and does NOT increment failedPinAttempts
        val forgedBody = "pin=$wrongPin&csrf=$csrfToken"
        val forgedResp = httpRequest(
            "POST /bagla HTTP/1.1\r\n" +
                "Host: 127.0.0.1:$port\r\n" +
                "Origin: http://evil.example\r\n" +
                "Sec-Fetch-Site: cross-site\r\n" +
                "Content-Type: application/x-www-form-urlencoded\r\n" +
                "Content-Length: ${forgedBody.length}\r\n" +
                "Connection: close\r\n\r\n" +
                forgedBody
        )
        assertTrue(forgedResp.startsWith("HTTP/1.1 403 Forbidden\r\n"))
        assertTrue(forgedResp.contains("X-Frame-Options: DENY\r\n"))
        assertEquals(0, pairingManager.failedPinAttempts())

        // 3) POST /bagla without CSRF token is rejected with 403 and does NOT increment failedPinAttempts
        val noCsrfBody = "pin=$wrongPin"
        val noCsrfResp = httpRequest(
            "POST /bagla HTTP/1.1\r\n" +
                "Host: 127.0.0.1:$port\r\n" +
                "Origin: http://127.0.0.1:$port\r\n" +
                "Sec-Fetch-Site: same-origin\r\n" +
                "Content-Type: application/x-www-form-urlencoded\r\n" +
                "Content-Length: ${noCsrfBody.length}\r\n" +
                "Connection: close\r\n\r\n" +
                noCsrfBody
        )
        assertTrue(noCsrfResp.startsWith("HTTP/1.1 403 Forbidden\r\n"))
        assertEquals(0, pairingManager.failedPinAttempts())

        // 4) Normal browser POST /bagla with valid Origin, Sec-Fetch-Site, CSRF token, and PIN succeeds
        val validBody = "pin=$pin&csrf=$csrfToken"
        val okResp = httpRequest(
            "POST /bagla HTTP/1.1\r\n" +
                "Host: 127.0.0.1:$port\r\n" +
                "Origin: http://127.0.0.1:$port\r\n" +
                "Sec-Fetch-Site: same-origin\r\n" +
                "Content-Type: application/x-www-form-urlencoded\r\n" +
                "Content-Length: ${validBody.length}\r\n" +
                "Connection: close\r\n\r\n" +
                validBody
        )
        assertTrue(okResp.startsWith("HTTP/1.1 200 OK\r\n"))
        assertTrue(okResp.contains("download=\"tablete-baglan.sh\""))
    }


    @Test
    fun chunkedReader_multipleLinesInSinglePacketAndNextLineCrDoesNotCorruptCurrent() = runBlocking {
        val observedTitles = CopyOnWriteArrayList<String>()
        val track2Latch = CountDownLatch(1)
        val beforeCrLatch = CountDownLatch(1)
        val srv = MediaReceiverServer(
            port = 0,
            pairingManager = pairingManager,
            onSnapshot = { snap ->
                val title = snap.activeState?.title ?: return@MediaReceiverServer
                observedTitles.add(title)
                if (title == "Track-2") track2Latch.countDown()
                if (title == "Before-CR") beforeCrLatch.countDown()
            }
        )
        server = srv
        srv.start()
        val port = srv.awaitBoundPort()

        val pin = pairingManager.generatePin()
        val token = ((MediaProtocol.parseLine(pairOverTcp(port, pin, "pc-multi", "PC-Multi")) as MediaProtocol.ParseResult.Ok)
            .message as MediaProtocol.MediaMessage.PairedResponse).token

        val (sock, reader) = connectAndAuth(port, "pc-multi", "PC-Multi", token)
        sock.use { clientSock ->
            val out = clientSock.getOutputStream()
            // Tek TCP yazımında art arda 3 NDJSON satırı
            val batch = buildString {
                append("""{"type":"state","status":"playing","media_kind":"music","aspect":"1:1","app":"Sp","title":"Track-1","artist":"A","art_hash":""}""").append('\n')
                append("""{"type":"state","status":"playing","media_kind":"music","aspect":"1:1","app":"Sp","title":"Track-2","artist":"A","art_hash":""}""").append('\n')
                append("""{"type":"ping"}""").append('\n')
            }
            out.write(batch.toByteArray(Charsets.UTF_8))
            out.flush()

            val pongLine = reader.readLine()
            assertNotNull("Expected pong after pipelined NDJSON lines", pongLine)
            assertEquals(
                MediaProtocol.MediaMessage.Pong,
                (MediaProtocol.parseLine(pongLine!!) as MediaProtocol.ParseResult.Ok).message
            )
            assertTrue("Expected Track-2 snapshot", track2Latch.await(3, TimeUnit.SECONDS))
            assertTrue("Expected Track-1 to be observed before Track-2: $observedTitles", observedTitles.contains("Track-1"))

            // Geçerli satır + hemen ardından \r\n içeren bozuk satır aynı pakette:
            // sonraki satırın \r karakteri geçerli satırı bozmamalı, ancak ikinci satır bad_request ile reddedilmeli.
            val mixedBatch =
                """{"type":"state","status":"playing","media_kind":"music","aspect":"1:1","app":"Sp","title":"Before-CR","artist":"A","art_hash":""}""" +
                    "\n" +
                    """{"type":"ping"}""" +
                    "\r\n"
            out.write(mixedBatch.toByteArray(Charsets.UTF_8))
            out.flush()

            assertTrue("Valid line before CR line must still be processed", beforeCrLatch.await(3, TimeUnit.SECONDS))
            val errLine = reader.readLine()
            assertNotNull("Expected bad_request for CR line", errLine)
            val parsed = MediaProtocol.parseLine(errLine!!) as MediaProtocol.ParseResult.Ok
            assertEquals(MediaProtocol.ERR_BAD_REQUEST, (parsed.message as MediaProtocol.MediaMessage.ErrorMessage).reason)
        }
    }

    @Test
    fun chunkedReader_multiChunkUtf8FrameAcross8KiBBoundary() = runBlocking {
        val receivedTitle = CopyOnWriteArrayList<String>()
        val latch = CountDownLatch(1)
        val srv = MediaReceiverServer(
            port = 0,
            pairingManager = pairingManager,
            onSnapshot = { snap ->
                val title = snap.activeState?.title ?: return@MediaReceiverServer
                if (title.length > 8192) {
                    receivedTitle.add(title)
                    latch.countDown()
                }
            }
        )
        server = srv
        srv.start()
        val port = srv.awaitBoundPort()

        val pin = pairingManager.generatePin()
        val token = ((MediaProtocol.parseLine(pairOverTcp(port, pin, "pc-utf8", "PC-UTF8")) as MediaProtocol.ParseResult.Ok)
            .message as MediaProtocol.MediaMessage.PairedResponse).token

        // 8192 bayt sınırını çok baytlı UTF-8 karakterlerle (2, 3 ve 4 bayt) aşan başlık
        val multiByteChunk = "Şarkı-ğüşöçıİ-🎵-"
        val longTitle = "A".repeat(8100) + multiByteChunk.repeat(300) + "B".repeat(4000)
        assertTrue("Expected multi-chunk UTF-8 payload > 16 KiB", longTitle.toByteArray(Charsets.UTF_8).size > 16_384)

        val (sock, _) = connectAndAuth(port, "pc-utf8", "PC-UTF8", token)
        sock.use { clientSock ->
            val msg = """{"type":"state","status":"playing","media_kind":"music","aspect":"1:1","app":"Sp","title":"$longTitle","artist":"Sanatçı","art_hash":""}""" + "\n"
            clientSock.getOutputStream().write(msg.toByteArray(Charsets.UTF_8))
            clientSock.getOutputStream().flush()
            assertTrue("Expected multi-chunk UTF-8 frame to be decoded", latch.await(3, TimeUnit.SECONDS))
            assertEquals(longTitle, receivedTitle.first())
        }
    }

    @Test
    fun chunkedReader_exactMaxLineBytesAcceptedAndPlusOneRejected() = runBlocking {
        val customMaxLineBytes = 10_000
        val exactLatch = CountDownLatch(1)
        val receivedTitles = CopyOnWriteArrayList<String>()
        val srv = MediaReceiverServer(
            port = 0,
            pairingManager = pairingManager,
            maxLineBytes = customMaxLineBytes,
            onSnapshot = { snap ->
                val title = snap.activeState?.title ?: return@MediaReceiverServer
                receivedTitles.add(title)
                exactLatch.countDown()
            }
        )
        server = srv
        srv.start()
        val port = srv.awaitBoundPort()

        val pin = pairingManager.generatePin()
        val token = ((MediaProtocol.parseLine(pairOverTcp(port, pin, "pc-bound", "PC-Bound")) as MediaProtocol.ParseResult.Ok)
            .message as MediaProtocol.MediaMessage.PairedResponse).token

        val prefix = """{"type":"state","status":"playing","media_kind":"music","aspect":"1:1","app":"Sp","title":""""
        val suffix = """","artist":"A","art_hash":""}"""
        val overhead = prefix.toByteArray(Charsets.UTF_8).size + suffix.toByteArray(Charsets.UTF_8).size
        val exactPad = "x".repeat(customMaxLineBytes - overhead)
        val exactLine = "$prefix$exactPad$suffix"
        assertEquals(customMaxLineBytes, exactLine.toByteArray(Charsets.UTF_8).size)

        val (sock, reader) = connectAndAuth(port, "pc-bound", "PC-Bound", token)
        sock.use { clientSock ->
            val out = clientSock.getOutputStream()
            // Tam maxLineBytes kabul edilmeli
            out.write((exactLine + "\n").toByteArray(Charsets.UTF_8))
            out.flush()
            assertTrue("Expected exact maxLineBytes frame to be accepted", exactLatch.await(3, TimeUnit.SECONDS))
            assertEquals(exactPad, receivedTitles.first())

            // maxLineBytes + 1 reddedilmeli
            val overLine = "$prefix${exactPad}y$suffix"
            assertEquals(customMaxLineBytes + 1, overLine.toByteArray(Charsets.UTF_8).size)
            out.write((overLine + "\n").toByteArray(Charsets.UTF_8))
            out.flush()

            val errLine = reader.readLine()
            assertNotNull("Expected bad_request for maxLineBytes + 1", errLine)
            val parsed = MediaProtocol.parseLine(errLine!!) as MediaProtocol.ParseResult.Ok
            assertEquals(MediaProtocol.ERR_BAD_REQUEST, (parsed.message as MediaProtocol.MediaMessage.ErrorMessage).reason)
        }
    }

    @Test
    fun chunkedReader_rejectsInvalidUtf8AndHandlesTruncatedEof() = runBlocking {
        val errors = CopyOnWriteArrayList<Throwable>()
        val srv = MediaReceiverServer(
            port = 0,
            pairingManager = pairingManager,
            onError = { errors.add(it) }
        )
        server = srv
        srv.start()
        val port = srv.awaitBoundPort()

        val pin = pairingManager.generatePin()
        val token = ((MediaProtocol.parseLine(pairOverTcp(port, pin, "pc-bad", "PC-Bad")) as MediaProtocol.ParseResult.Ok)
            .message as MediaProtocol.MediaMessage.PairedResponse).token

        // 1) Bozuk UTF-8 bayt dizisi reddi
        val (sock1, reader1) = connectAndAuth(port, "pc-bad", "PC-Bad", token)
        sock1.use { clientSock ->
            val invalidUtf8 = byteArrayOf(
                '{'.code.toByte(),
                0xFF.toByte(),
                0xFE.toByte(),
                '}'.code.toByte(),
                '\n'.code.toByte()
            )
            clientSock.getOutputStream().write(invalidUtf8)
            clientSock.getOutputStream().flush()
            val errLine = reader1.readLine()
            assertNotNull("Expected bad_request for invalid UTF-8", errLine)
            val parsed = MediaProtocol.parseLine(errLine!!) as MediaProtocol.ParseResult.Ok
            assertEquals(MediaProtocol.ERR_BAD_REQUEST, (parsed.message as MediaProtocol.MediaMessage.ErrorMessage).reason)
        }

        // 2) Satır sonu olmadan EOF kesintisi
        val (sock2, reader2) = connectAndAuth(port, "pc-bad", "PC-Bad", token)
        sock2.use { clientSock ->
            val out = clientSock.getOutputStream()
            out.write("""{"type":"ping"}""".toByteArray(Charsets.UTF_8) + "\n".toByteArray(Charsets.UTF_8))
            out.flush()
            assertTrue(reader2.readLine().contains("pong"))

            out.write("""{"type":"state","status":"playing""".toByteArray(Charsets.UTF_8))
            out.flush()
            clientSock.shutdownOutput()

            val errLine = reader2.readLine()
            assertNotNull("Expected bad_request on truncated frame at EOF", errLine)
            val parsed = MediaProtocol.parseLine(errLine!!) as MediaProtocol.ParseResult.Ok
            assertEquals(MediaProtocol.ERR_BAD_REQUEST, (parsed.message as MediaProtocol.MediaMessage.ErrorMessage).reason)
            assertNull("Expected server to close socket after truncated EOF", reader2.readLine())
        }

        assertTrue("Expected zero server errors, got: $errors", errors.isEmpty())
    }

    @Test
    fun chunkedReader_200KiBCoverFrame_keepsClockCallsUnder100AndFast() = runBlocking {
        val clockCalls = AtomicLong(0L)
        val receivedArtSize = AtomicLong(-1L)
        val artLatch = CountDownLatch(1)
        val srv = MediaReceiverServer(
            port = 0,
            pairingManager = pairingManager,
            clockMs = {
                clockCalls.incrementAndGet()
                System.currentTimeMillis()
            },
            onSnapshot = { snap ->
                val state = snap.activeState ?: return@MediaReceiverServer
                if (state.artHash == "cover-200k") {
                    receivedArtSize.set(state.artBase64?.length?.toLong() ?: -1L)
                    artLatch.countDown()
                }
            }
        )
        server = srv
        srv.start()
        val port = srv.awaitBoundPort()

        val pin = pairingManager.generatePin()
        val token = ((MediaProtocol.parseLine(pairOverTcp(port, pin, "pc-art", "PC-Art")) as MediaProtocol.ParseResult.Ok)
            .message as MediaProtocol.MediaMessage.PairedResponse).token

        val (sock, reader) = connectAndAuth(port, "pc-art", "PC-Art", token)
        sock.use { clientSock ->
            val out = clientSock.getOutputStream()
            // Kimlik doğrulamasının tamamlandığını doğrula
            out.write(("{\"type\":\"ping\"}\n").toByteArray(Charsets.UTF_8))
            out.flush()
            assertTrue(reader.readLine().contains("pong"))

            val artSize = 200 * 1024
            val artPayload = "A".repeat(artSize)
            val frameBytes = (
                """{"type":"state","status":"playing","media_kind":"music","aspect":"1:1","app":"Spotify","title":"Cover Test","artist":"Artist","art_hash":"cover-200k","art_b64":"$artPayload"}""" +
                    "\n"
                ).toByteArray(Charsets.UTF_8)

            val callsBefore = clockCalls.get()
            val startNs = System.nanoTime()

            out.write(frameBytes)
            out.flush()

            assertTrue("Expected 200 KiB cover frame to be received", artLatch.await(3, TimeUnit.SECONDS))
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
            val callsDelta = clockCalls.get() - callsBefore

            assertEquals(artSize.toLong(), receivedArtSize.get())
            assertTrue(
                "Expected clockMs() calls for 200 KiB frame to stay < 100, actual=$callsDelta",
                callsDelta < 100L
            )
            assertTrue(
                "Expected 200 KiB frame read to complete quickly (< 2000ms), actual=${elapsedMs}ms",
                elapsedMs < 2_000L
            )
        }
    }


    private fun awaitSocketClosedByServer(sock: Socket): Boolean {
        return try {
            sock.soTimeout = 1_500
            sock.getInputStream().read() == -1
        } catch (_: IOException) {
            true
        }
    }

    private fun pingAndExpectPong(sock: Socket, reader: BufferedReader) {
        sock.getOutputStream().write("""{"type":"ping"}""" .toByteArray(Charsets.UTF_8) + byteArrayOf('\n'.code.toByte()))
        sock.getOutputStream().flush()
        val line = reader.readLine()
        assertNotNull("Expected pong response", line)
        val parsed = MediaProtocol.parseLine(line!!) as MediaProtocol.ParseResult.Ok
        assertEquals(MediaProtocol.MediaMessage.Pong, parsed.message)
    }

    @Test
    fun maxConcurrentConnections_rejectsExcessAndReleasesQuotaOnDisconnect() = runBlocking {
        val errors = CopyOnWriteArrayList<Throwable>()
        val srv = MediaReceiverServer(
            port = 0,
            pairingManager = pairingManager,
            maxConcurrentConnections = 2,
            maxConnectionsPerIp = 10,
            onError = { errors.add(it) }
        )
        server = srv
        srv.start()
        val port = srv.awaitBoundPort()

        val tok1 = (pairingManager.completePairing(pairingManager.generatePin(), "tot-1", "Tot-1") as PairResult.Success).token
        val tok2 = (pairingManager.completePairing(pairingManager.generatePin(), "tot-2", "Tot-2") as PairResult.Success).token
        val tok3 = (pairingManager.completePairing(pairingManager.generatePin(), "tot-3", "Tot-3") as PairResult.Success).token

        val (sock1, reader1) = connectAndAuth(port, "tot-1", "Tot-1", tok1)
        val (sock2, reader2) = connectAndAuth(port, "tot-2", "Tot-2", tok2)
        try {
            pingAndExpectPong(sock1, reader1)
            pingAndExpectPong(sock2, reader2)

            // 3rd connection exceeds maxConcurrentConnections=2 -> immediately closed
            Socket("127.0.0.1", port).use { rejected ->
                assertTrue("Expected 3rd connection to be rejected when total limit is reached", awaitSocketClosedByServer(rejected))
            }

            // Existing connections and accept loop remain healthy
            assertTrue(srv.isRunning)
            pingAndExpectPong(sock1, reader1)
            pingAndExpectPong(sock2, reader2)

            // Close sock1 and wait until server observes disconnect and releases quota
            sock1.close()
            val deadline = System.currentTimeMillis() + 2_000L
            while (srv.getConnectedPcs().size > 1 && System.currentTimeMillis() < deadline) {
                Thread.sleep(20L)
            }
            assertEquals(1, srv.getConnectedPcs().size)

            // New connection is now accepted
            val (sock3, reader3) = connectAndAuth(port, "tot-3", "Tot-3", tok3)
            sock3.use {
                pingAndExpectPong(it, reader3)
            }
        } finally {
            try { sock1.close() } catch (_: Throwable) {}
            try { sock2.close() } catch (_: Throwable) {}
        }
        assertTrue("Expected zero server errors, got: $errors", errors.isEmpty())
    }

    @Test
    fun maxConnectionsPerIp_enforcesPerIpQuotaAndReleasesOnDisconnect() = runBlocking {
        val errors = CopyOnWriteArrayList<Throwable>()
        val srv = MediaReceiverServer(
            port = 0,
            pairingManager = pairingManager,
            maxConcurrentConnections = 10,
            maxConnectionsPerIp = 2,
            onError = { errors.add(it) }
        )
        server = srv
        srv.start()
        val port = srv.awaitBoundPort()

        val tok1 = (pairingManager.completePairing(pairingManager.generatePin(), "ip-1", "IP-1") as PairResult.Success).token
        val tok2 = (pairingManager.completePairing(pairingManager.generatePin(), "ip-2", "IP-2") as PairResult.Success).token
        val tok3 = (pairingManager.completePairing(pairingManager.generatePin(), "ip-3", "IP-3") as PairResult.Success).token

        val (sock1, reader1) = connectAndAuth(port, "ip-1", "IP-1", tok1)
        val (sock2, reader2) = connectAndAuth(port, "ip-2", "IP-2", tok2)
        try {
            pingAndExpectPong(sock1, reader1)
            pingAndExpectPong(sock2, reader2)

            // 3rd connection from same IP (127.0.0.1) exceeds maxConnectionsPerIp=2 -> rejected
            Socket("127.0.0.1", port).use { rejected ->
                assertTrue("Expected 3rd connection from same IP to be rejected", awaitSocketClosedByServer(rejected))
            }

            // A different client IP (127.0.0.2) is still allowed under maxConcurrentConnections=10
            val otherIpSocket = try {
                Socket(InetAddress.getByName("127.0.0.1"), port, InetAddress.getByName("127.0.0.2"), 0)
            } catch (_: IOException) {
                null
            }
            if (otherIpSocket != null) {
                otherIpSocket.use { altSock ->
                    altSock.soTimeout = 3_000
                    val (altReader, _) = performMutualAuth(altSock, "ip-3", "IP-3", tok3)
                    pingAndExpectPong(altSock, altReader)
                }
            }

            // Close sock1 from 127.0.0.1 -> per-IP quota is released
            sock1.close()
            val deadline = System.currentTimeMillis() + 2_000L
            while (srv.getConnectedPcs().any { it.deviceId == "ip-1" } && System.currentTimeMillis() < deadline) {
                Thread.sleep(20L)
            }
            assertFalse(srv.getConnectedPcs().any { it.deviceId == "ip-1" })

            // Now a new connection from 127.0.0.1 succeeds again
            val (sockReconnected, readerReconnected) = connectAndAuth(port, "ip-1", "IP-1", tok1)
            sockReconnected.use {
                pingAndExpectPong(it, readerReconnected)
            }
        } finally {
            try { sock1.close() } catch (_: Throwable) {}
            try { sock2.close() } catch (_: Throwable) {}
        }
        assertTrue("Expected zero server errors, got: $errors", errors.isEmpty())
    }

    @Test
    fun preAuthTimeout_disconnectsUnauthenticatedClientBeforeInactivityTimeout() = runBlocking {
        val errors = CopyOnWriteArrayList<Throwable>()
        val srv = MediaReceiverServer(
            port = 0,
            pairingManager = pairingManager,
            pingIntervalMs = 5_000L,
            inactivityTimeoutMs = 10_000L,
            preAuthTimeoutMs = 250L,
            onError = { errors.add(it) }
        )
        server = srv
        srv.start()
        val port = srv.awaitBoundPort()

        // 1) Idle unauthenticated client is disconnected at preAuthTimeoutMs (250ms), well before inactivityTimeoutMs (10s)
        Socket("127.0.0.1", port).use { sock ->
            sock.soTimeout = 2_000
            val startNs = System.nanoTime()
            assertEquals(-1, sock.getInputStream().read())
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
            assertTrue("Expected pre-auth disconnect around 250ms, actual=${elapsedMs}ms", elapsedMs in 150L..1_200L)
        }

        // 2) Authenticated client remains alive past preAuthTimeoutMs
        val tok = (pairingManager.completePairing(pairingManager.generatePin(), "auth-ok", "Auth-OK") as PairResult.Success).token
        val (authSock, authReader) = connectAndAuth(port, "auth-ok", "Auth-OK", tok)
        authSock.use {
            pingAndExpectPong(it, authReader)
            Thread.sleep(400L)
            pingAndExpectPong(it, authReader)
        }

        assertTrue("Expected zero server errors, got: $errors", errors.isEmpty())
    }

    @Test
    fun slowBrowserHttpClient_disconnectsWithinPreAuthTimeout() = runBlocking {
        val errors = CopyOnWriteArrayList<Throwable>()
        val srv = MediaReceiverServer(
            port = 0,
            pairingManager = pairingManager,
            inactivityTimeoutMs = 10_000L,
            preAuthTimeoutMs = 250L,
            agentZip = { byteArrayOf(1, 2, 3) },
            onError = { errors.add(it) }
        )
        server = srv
        srv.start()
        val port = srv.awaitBoundPort()

        // 1) Slow HTTP header trickle
        Socket("127.0.0.1", port).use { sock ->
            sock.soTimeout = 2_000
            val startNs = System.nanoTime()
            val closedAtMs = AtomicLong(-1L)
            val closedLatch = CountDownLatch(1)

            val readerThread = Thread {
                try {
                    val input = sock.getInputStream()
                    while (input.read() != -1) {
                        // Drain until closed
                    }
                } catch (_: IOException) {
                    // Closed by peer
                } finally {
                    closedAtMs.compareAndSet(-1L, (System.nanoTime() - startNs) / 1_000_000L)
                    closedLatch.countDown()
                }
            }.apply {
                isDaemon = true
                start()
            }

            val out = sock.getOutputStream()
            out.write("GET / HTTP/1.1\r\n".toByteArray(Charsets.US_ASCII))
            out.flush()
            for (i in 0 until 30) {
                if (closedLatch.count == 0L) break
                Thread.sleep(35L)
                try {
                    out.write("X-Slow-$i: a\r\n".toByteArray(Charsets.US_ASCII))
                    out.flush()
                } catch (_: IOException) {
                    break
                }
            }

            assertTrue("Expected server to close slow HTTP header socket", closedLatch.await(1_500, TimeUnit.MILLISECONDS))
            readerThread.join(500L)
            val elapsedMs = closedAtMs.get()
            assertTrue("Expected slow HTTP header disconnect around 250ms, actual=${elapsedMs}ms", elapsedMs in 150L..1_200L)
        }

        // 2) Slow HTTP body trickle
        Socket("127.0.0.1", port).use { sock ->
            sock.soTimeout = 2_000
            val startNs = System.nanoTime()
            val closedAtMs = AtomicLong(-1L)
            val closedLatch = CountDownLatch(1)

            val readerThread = Thread {
                try {
                    val input = sock.getInputStream()
                    while (input.read() != -1) {
                        // Drain until closed
                    }
                } catch (_: IOException) {
                    // Closed by peer
                } finally {
                    closedAtMs.compareAndSet(-1L, (System.nanoTime() - startNs) / 1_000_000L)
                    closedLatch.countDown()
                }
            }.apply {
                isDaemon = true
                start()
            }

            val out = sock.getOutputStream()
            out.write("POST /pair HTTP/1.1\r\nContent-Length: 40\r\n\r\n".toByteArray(Charsets.US_ASCII))
            out.flush()
            for (i in 0 until 30) {
                if (closedLatch.count == 0L) break
                Thread.sleep(35L)
                try {
                    out.write('a'.code)
                    out.flush()
                } catch (_: IOException) {
                    break
                }
            }

            assertTrue("Expected server to close slow HTTP body socket", closedLatch.await(1_500, TimeUnit.MILLISECONDS))
            readerThread.join(500L)
            val elapsedMs = closedAtMs.get()
            assertTrue("Expected slow HTTP body disconnect around 250ms, actual=${elapsedMs}ms", elapsedMs in 150L..1_200L)
        }

        assertTrue("Expected zero server errors, got: $errors", errors.isEmpty())
    }


    @Test
    fun sendSeekAndSelectSource_trimTargetFallbackToActiveAndClampNegativePosition() = runBlocking {
        val activeLatch = CountDownLatch(1)
        val srv = MediaReceiverServer(
            port = 0,
            pairingManager = pairingManager,
            onSnapshot = { snap ->
                if (snap.activeState?.title == "Track B") {
                    activeLatch.countDown()
                }
            }
        )
        server = srv
        srv.start()
        val port = srv.awaitBoundPort()

        // Aktif oturum yokken false dönmeli
        assertFalse(srv.sendSeek(1_000L))
        assertFalse(srv.sendSelectSource("Spotify"))

        fun pair(id: String): String {
            val pin = pairingManager.generatePin()
            val reply = MediaProtocol.parseLine(pairOverTcp(port, pin, id, id.uppercase()))
            return ((reply as MediaProtocol.ParseResult.Ok).message as MediaProtocol.MediaMessage.PairedResponse).token
        }

        val tokA = pair("pc-a")
        val tokB = pair("pc-b")

        val (sockA, readerA) = connectAndAuth(port, "pc-a", "PC-A", tokA)
        val (sockB, readerB) = connectAndAuth(port, "pc-b", "PC-B", tokB)
        try {
            // PC-A kimlik doğrulamasının tamamlandığını ping/pong ile doğrula
            sockA.getOutputStream().write("{\"type\":\"ping\"}\n".toByteArray(Charsets.UTF_8))
            sockA.getOutputStream().flush()
            assertEquals(
                MediaProtocol.MediaMessage.Pong,
                (MediaProtocol.parseLine(readerA.readLine()) as MediaProtocol.ParseResult.Ok).message
            )

            // PC-B çalan durum göndererek aktif oturum olsun
            sockB.getOutputStream().write(
                ("""{"type":"state","status":"playing","media_kind":"music","aspect":"1:1","app":"Spotify","title":"Track B","artist":"ArtB","art_hash":""}""" + "\n")
                    .toByteArray(Charsets.UTF_8)
            )
            sockB.getOutputStream().flush()
            assertTrue(activeLatch.await(3, TimeUnit.SECONDS))

            // Negatif konum 0L'ye kırpılır ve yalnızca boşluk içeren hedef aktif oturuma (pc-b) düşer
            assertTrue(srv.sendSeek(-500L, "   "))
            val seekB = (MediaProtocol.parseLine(readerB.readLine()) as MediaProtocol.ParseResult.Ok)
                .message as MediaProtocol.MediaMessage.SeekCommandMessage
            assertEquals(0L, seekB.positionMs)
            assertNotNull(seekB.mac)

            // Boşluklu hedef cihaz kimliği kırpılarak ilgili cihaza (pc-a) gönderilir
            assertTrue(srv.sendSeek(42_000L, "  pc-a  "))
            val seekA = (MediaProtocol.parseLine(readerA.readLine()) as MediaProtocol.ParseResult.Ok)
                .message as MediaProtocol.MediaMessage.SeekCommandMessage
            assertEquals(42_000L, seekA.positionMs)
            assertNotNull(seekA.mac)

            // sendSelectSource: boşluklu hedef cihaz ve aktif oturuma geri dönüş (null ve boşluk)
            assertTrue(srv.sendSelectSource("Spotify", "  pc-a  "))
            val srcA = (MediaProtocol.parseLine(readerA.readLine()) as MediaProtocol.ParseResult.Ok)
                .message as MediaProtocol.MediaMessage.SelectSourceMessage
            assertEquals("Spotify", srcA.source)
            assertNotNull(srcA.mac)

            assertTrue(srv.sendSelectSource("YouTube"))
            val srcB1 = (MediaProtocol.parseLine(readerB.readLine()) as MediaProtocol.ParseResult.Ok)
                .message as MediaProtocol.MediaMessage.SelectSourceMessage
            assertEquals("YouTube", srcB1.source)
            assertNotNull(srcB1.mac)

            assertTrue(srv.sendSelectSource("Chrome", "   "))
            val srcB2 = (MediaProtocol.parseLine(readerB.readLine()) as MediaProtocol.ParseResult.Ok)
                .message as MediaProtocol.MediaMessage.SelectSourceMessage
            assertEquals("Chrome", srcB2.source)
            assertNotNull(srcB2.mac)

            // Bilinmeyen hedef cihaz aktif oturuma düşmeden false döner
            assertFalse(srv.sendSeek(10_000L, "unknown-pc"))
            assertFalse(srv.sendSelectSource("Spotify", "unknown-pc"))

            // sendDeckExec hiçbir zaman aktif oturuma geri dönmez
            assertFalse(srv.sendDeckExec("   ", "lock"))
            assertFalse(srv.sendDeckExec("unknown-pc", "lock"))
        } finally {
            sockA.close()
            sockB.close()
        }
    }

    @Test
    fun authenticatedSession_rejectsPairAndAuthRequestsWithBadRequestAndCloses() = runBlocking {
        val srv = MediaReceiverServer(port = 0, pairingManager = pairingManager)
        server = srv
        srv.start()
        val port = srv.awaitBoundPort()

        val pin = pairingManager.generatePin()
        val token = ((MediaProtocol.parseLine(pairOverTcp(port, pin, "pc-1", "PC-1")) as MediaProtocol.ParseResult.Ok)
            .message as MediaProtocol.MediaMessage.PairedResponse).token

        // 1) Kimlik doğrulamalı sokette PairRequest -> ERR_BAD_REQUEST + bağlantı kapanır
        val (sockPair, readerPair) = connectAndAuth(port, "pc-1", "PC-1", token)
        sockPair.use { sock ->
            sock.getOutputStream().write("{\"type\":\"ping\"}\n".toByteArray(Charsets.UTF_8))
            sock.getOutputStream().flush()
            assertEquals(
                MediaProtocol.MediaMessage.Pong,
                (MediaProtocol.parseLine(readerPair.readLine()) as MediaProtocol.ParseResult.Ok).message
            )

            val pairLine = """{"type":"pair","pin":"123456","device_id":"pc-1","device_name":"PC-1"}""" + "\n"
            sock.getOutputStream().write(pairLine.toByteArray(Charsets.UTF_8))
            sock.getOutputStream().flush()

            val errLine = readerPair.readLine()
            assertNotNull("Expected ERR_BAD_REQUEST response for PairRequest on authenticated socket", errLine)
            val parsed = MediaProtocol.parseLine(errLine!!) as MediaProtocol.ParseResult.Ok
            assertEquals(
                MediaProtocol.ERR_BAD_REQUEST,
                (parsed.message as MediaProtocol.MediaMessage.ErrorMessage).reason
            )
            assertNull("Expected server to close socket after authenticated PairRequest", readerPair.readLine())
        }

        // 2) Kimlik doğrulamalı sokette AuthRequest -> ERR_BAD_REQUEST + bağlantı kapanır
        val (sockAuth, readerAuth) = connectAndAuth(port, "pc-1", "PC-1", token)
        sockAuth.use { sock ->
            sock.getOutputStream().write("{\"type\":\"ping\"}\n".toByteArray(Charsets.UTF_8))
            sock.getOutputStream().flush()
            assertEquals(
                MediaProtocol.MediaMessage.Pong,
                (MediaProtocol.parseLine(readerAuth.readLine()) as MediaProtocol.ParseResult.Ok).message
            )

            val authLine = """{"type":"auth","device_id":"pc-1","device_name":"PC-1","token":"$token"}""" + "\n"
            sock.getOutputStream().write(authLine.toByteArray(Charsets.UTF_8))
            sock.getOutputStream().flush()

            val errLine = readerAuth.readLine()
            assertNotNull("Expected ERR_BAD_REQUEST response for AuthRequest on authenticated socket", errLine)
            val parsed = MediaProtocol.parseLine(errLine!!) as MediaProtocol.ParseResult.Ok
            assertEquals(
                MediaProtocol.ERR_BAD_REQUEST,
                (parsed.message as MediaProtocol.MediaMessage.ErrorMessage).reason
            )
            assertNull("Expected server to close socket after authenticated AuthRequest", readerAuth.readLine())
        }
    }

    @Test
    fun preAuthMessages_rejectAllAuthenticatedTypesWithUnauthorizedAndClose() = runBlocking {
        val srv = MediaReceiverServer(port = 0, pairingManager = pairingManager)
        server = srv
        srv.start()
        val port = srv.awaitBoundPort()

        val authRequiredFrames = listOf(
            """{"type":"state","status":"playing","media_kind":"music","aspect":"1:1","app":"Sp","title":"T","artist":"A","art_hash":""}""",
            """{"type":"deck_config"}""",
            """{"type":"host_stats","cpu_percent":12.5,"ram_used_mb":4096,"ram_total_mb":16384,"disk_used_percent":45.0}""",
            """{"type":"agents","items":[{"app":"Claude","title":"Task","state":"working"}]}""",
            """{"type":"presence","in_meeting":true,"mic_active":true,"app":"Teams"}""",
            """{"type":"teams_unread","count":2,"read":false}""",
            """{"type":"work_notifications","items":[{"id":"n1","app":"Teams","title":"Hi","body":"Msg","timestamp":"10:00"}]}""",
            """{"type":"ping"}""",
            """{"type":"pong"}"""
        )

        for (frame in authRequiredFrames) {
            Socket("127.0.0.1", port).use { sock ->
                sock.soTimeout = 3_000
                sock.getOutputStream().write((frame + "\n").toByteArray(Charsets.UTF_8))
                sock.getOutputStream().flush()
                val reader = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.UTF_8))
                val line = reader.readLine()
                assertNotNull("Expected ERR_UNAUTHORIZED for pre-auth frame: $frame", line)
                val parsed = MediaProtocol.parseLine(line!!) as MediaProtocol.ParseResult.Ok
                assertEquals(
                    "Expected ERR_UNAUTHORIZED for pre-auth frame: $frame",
                    MediaProtocol.ERR_UNAUTHORIZED,
                    (parsed.message as MediaProtocol.MediaMessage.ErrorMessage).reason
                )
                assertNull("Expected socket to close after pre-auth frame: $frame", reader.readLine())
            }
        }
    }

    @Test
    fun serverOnlyMessages_rejectWithBadRequestBeforeAndAfterAuth() = runBlocking {
        val srv = MediaReceiverServer(port = 0, pairingManager = pairingManager)
        server = srv
        srv.start()
        val port = srv.awaitBoundPort()

        val pin = pairingManager.generatePin()
        val token = ((MediaProtocol.parseLine(pairOverTcp(port, pin, "pc-srv-only", "PC-SrvOnly")) as MediaProtocol.ParseResult.Ok)
            .message as MediaProtocol.MediaMessage.PairedResponse).token

        val serverOnlyFrames = listOf(
            """{"type":"cmd","action":"next"}""",
            """{"type":"cmd","action":"seek","position_ms":1000}""",
            """{"type":"cmd","action":"select_source","source":"Spotify"}""",
            """{"type":"deck_exec","button_id":"lock"}""",
            """{"type":"paired","token":"${"a".repeat(64)}"}""",
            """{"type":"auth_ok","client_nonce":"${"1".repeat(32)}","server_nonce":"${"2".repeat(32)}","proof":"${"a".repeat(64)}","proto":3}""",
            """{"type":"error","reason":"bad_request"}"""
        )

        for (frame in serverOnlyFrames) {
            // 1) Pre-auth -> ERR_BAD_REQUEST (not ERR_UNAUTHORIZED) + close
            Socket("127.0.0.1", port).use { sock ->
                sock.soTimeout = 3_000
                sock.getOutputStream().write((frame + "\n").toByteArray(Charsets.UTF_8))
                sock.getOutputStream().flush()
                val reader = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.UTF_8))
                val line = reader.readLine()
                assertNotNull("Expected ERR_BAD_REQUEST for pre-auth server-only frame: $frame", line)
                val parsed = MediaProtocol.parseLine(line!!) as MediaProtocol.ParseResult.Ok
                assertEquals(
                    "Expected ERR_BAD_REQUEST for pre-auth server-only frame: $frame",
                    MediaProtocol.ERR_BAD_REQUEST,
                    (parsed.message as MediaProtocol.MediaMessage.ErrorMessage).reason
                )
                assertNull("Expected socket to close after pre-auth server-only frame: $frame", reader.readLine())
            }

            // 2) Post-auth -> ERR_BAD_REQUEST + close
            val (authSock, authReader) = connectAndAuth(port, "pc-srv-only", "PC-SrvOnly", token)
            authSock.use { sock ->
                pingAndExpectPong(sock, authReader)
                sock.getOutputStream().write((frame + "\n").toByteArray(Charsets.UTF_8))
                sock.getOutputStream().flush()
                val line = authReader.readLine()
                assertNotNull("Expected ERR_BAD_REQUEST for post-auth server-only frame: $frame", line)
                val parsed = MediaProtocol.parseLine(line!!) as MediaProtocol.ParseResult.Ok
                assertEquals(
                    "Expected ERR_BAD_REQUEST for post-auth server-only frame: $frame",
                    MediaProtocol.ERR_BAD_REQUEST,
                    (parsed.message as MediaProtocol.MediaMessage.ErrorMessage).reason
                )
                assertNull("Expected socket to close after post-auth server-only frame: $frame", authReader.readLine())
            }
        }
    }

    @Test
    fun homelabFeatureGate_ignoresHostStatsAndAgentsWhenDisabledAndForwardsWhenEnabled() = runBlocking {
        val hostStatsReceived = CopyOnWriteArrayList<Pair<String, PcHostStats>>()
        val agentsReceived = CopyOnWriteArrayList<Pair<String, List<PcAgent>>>()
        val hostStatsLatch = CountDownLatch(1)
        val agentsLatch = CountDownLatch(1)

        val srv = MediaReceiverServer(
            port = 0,
            pairingManager = pairingManager,
            onHostStats = { deviceId, stats ->
                hostStatsReceived.add(deviceId to stats)
                hostStatsLatch.countDown()
            },
            onAgents = { deviceId, items ->
                agentsReceived.add(deviceId to items)
                agentsLatch.countDown()
            }
        )
        server = srv
        srv.start()
        val port = srv.awaitBoundPort()

        val pin = pairingManager.generatePin()
        val token = ((MediaProtocol.parseLine(pairOverTcp(port, pin, "pc-hl", "PC-HL")) as MediaProtocol.ParseResult.Ok)
            .message as MediaProtocol.MediaMessage.PairedResponse).token

        val hostStatsFrame = """{"type":"host_stats","cpu_percent":42.5,"ram_used_mb":8192,"ram_total_mb":16384,"disk_used_percent":55.0}""" + "\n"
        val agentsFrame = """{"type":"agents","items":[{"app":"Claude","title":"Refactor","state":"working"}]}""" + "\n"

        // 1) HOMELAB kapalıyken mesajlar yok sayılır ve bağlantı açık kalır
        pairingManager.setFeature("pc-hl", PcFeature.HOMELAB, false)
        val (sock, reader) = connectAndAuth(port, "pc-hl", "PC-HL", token)
        sock.use { clientSock ->
            val out = clientSock.getOutputStream()
            out.write(hostStatsFrame.toByteArray(Charsets.UTF_8))
            out.write(agentsFrame.toByteArray(Charsets.UTF_8))
            out.flush()
            // Sunucunun önceki iki kareyi işlediğini ve bağlantıyı kapatmadığını ping/pong ile doğrula
            pingAndExpectPong(clientSock, reader)

            assertTrue("Expected host_stats to be ignored when HOMELAB is disabled", hostStatsReceived.isEmpty())
            assertTrue("Expected agents to be ignored when HOMELAB is disabled", agentsReceived.isEmpty())

            // 2) HOMELAB açıldığında aynı oturumda her iki geri çağrı da tetiklenir
            pairingManager.setFeature("pc-hl", PcFeature.HOMELAB, true)
            out.write(hostStatsFrame.toByteArray(Charsets.UTF_8))
            out.write(agentsFrame.toByteArray(Charsets.UTF_8))
            out.flush()

            assertTrue("Expected onHostStats callback when HOMELAB is enabled", hostStatsLatch.await(3, TimeUnit.SECONDS))
            assertTrue("Expected onAgents callback when HOMELAB is enabled", agentsLatch.await(3, TimeUnit.SECONDS))
            assertEquals(1, hostStatsReceived.size)
            assertEquals("pc-hl", hostStatsReceived[0].first)
            assertEquals(42.5, hostStatsReceived[0].second.cpuPercent, 0.01)
            assertEquals(1, agentsReceived.size)
            assertEquals("pc-hl", agentsReceived[0].first)
            assertEquals(1, agentsReceived[0].second.size)
            assertEquals("Refactor", agentsReceived[0].second[0].title)
        }
    }
}
