package com.vision.kiosk.media

import com.vision.kiosk.model.MediaCommand
import com.vision.kiosk.model.MediaDisplaySnapshot
import com.vision.kiosk.model.MediaPlaybackStatus
import com.vision.kiosk.model.PairResult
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

    private fun connectAndAuth(
        port: Int,
        deviceId: String,
        deviceName: String,
        token: String
    ): Pair<Socket, BufferedReader> {
        val sock = Socket("127.0.0.1", port).apply { soTimeout = 3_000 }
        val auth = """{"type":"auth","device_id":"$deviceId","device_name":"$deviceName","token":"$token"}""" + "\n"
        sock.getOutputStream().write(auth.toByteArray(Charsets.UTF_8))
        sock.getOutputStream().flush()
        val reader = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.UTF_8))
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
        assertEquals(
            MediaProtocol.MediaMessage.CommandMessage(MediaCommand.NEXT),
            (MediaProtocol.parseLine(readerB.readLine()) as MediaProtocol.ParseResult.Ok).message
        )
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
        assertEquals(
            MediaProtocol.MediaMessage.CommandMessage(MediaCommand.PREVIOUS),
            (MediaProtocol.parseLine(cmdLine) as MediaProtocol.ParseResult.Ok).message
        )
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
            assertEquals(MediaProtocol.MediaMessage.CommandMessage(MediaCommand.NEXT), parsed.message)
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
                val msg = (MediaProtocol.parseLine(line!!) as MediaProtocol.ParseResult.Ok).message
                assertEquals(MediaProtocol.MediaMessage.CommandMessage(MediaCommand.NEXT), msg)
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
                    assertEquals(MediaProtocol.MediaMessage.CommandMessage(MediaCommand.NEXT), parsed.message)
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
                assertEquals(MediaProtocol.MediaMessage.CommandMessage(MediaCommand.NEXT), parsed.message)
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
            assertEquals(
                MediaProtocol.MediaMessage.SeekCommandMessage(0L),
                (MediaProtocol.parseLine(readerB.readLine()) as MediaProtocol.ParseResult.Ok).message
            )

            // Boşluklu hedef cihaz kimliği kırpılarak ilgili cihaza (pc-a) gönderilir
            assertTrue(srv.sendSeek(42_000L, "  pc-a  "))
            assertEquals(
                MediaProtocol.MediaMessage.SeekCommandMessage(42_000L),
                (MediaProtocol.parseLine(readerA.readLine()) as MediaProtocol.ParseResult.Ok).message
            )

            // sendSelectSource: boşluklu hedef cihaz ve aktif oturuma geri dönüş (null ve boşluk)
            assertTrue(srv.sendSelectSource("Spotify", "  pc-a  "))
            assertEquals(
                MediaProtocol.MediaMessage.SelectSourceMessage("Spotify"),
                (MediaProtocol.parseLine(readerA.readLine()) as MediaProtocol.ParseResult.Ok).message
            )

            assertTrue(srv.sendSelectSource("YouTube"))
            assertEquals(
                MediaProtocol.MediaMessage.SelectSourceMessage("YouTube"),
                (MediaProtocol.parseLine(readerB.readLine()) as MediaProtocol.ParseResult.Ok).message
            )

            assertTrue(srv.sendSelectSource("Chrome", "   "))
            assertEquals(
                MediaProtocol.MediaMessage.SelectSourceMessage("Chrome"),
                (MediaProtocol.parseLine(readerB.readLine()) as MediaProtocol.ParseResult.Ok).message
            )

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
}
