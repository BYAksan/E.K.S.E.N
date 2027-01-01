package com.vision.kiosk.media

import com.vision.kiosk.model.PcFeature
import com.vision.kiosk.model.PairResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.security.SecureRandom

class MediaPairingManagerTest {

    private class MemStorage : PairedDeviceStorage {
        var json: String = "[]"
        override fun readJson(): String = json
        override fun writeJson(json: String) {
            this.json = json
        }
    }

    private class FixedIntSecureRandom(private val fixedInt: Int) : SecureRandom() {
        override fun nextInt(bound: Int): Int = fixedInt % bound
        override fun nextBytes(bytes: ByteArray) {
            for (i in bytes.indices) {
                bytes[i] = ((i * 31 + 7) and 0xFF).toByte()
            }
        }
    }

    private lateinit var storage: MemStorage
    private var fakeNowMs: Long = 1_700_000_000_000L
    private lateinit var manager: MediaPairingManager

    @Before
    fun setUp() {
        storage = MemStorage()
        manager = MediaPairingManager(
            storage = storage,
            nowMs = { fakeNowMs }
        )
    }

    @Test
    fun generatePin_preservesLeadingZerosAndSixDigits() {
        val deterministic = MediaPairingManager(
            storage = storage,
            nowMs = { fakeNowMs },
            random = FixedIntSecureRandom(42)
        )
        val pin = deterministic.generatePin()
        assertEquals("000042", pin)
        assertTrue(Regex("^\\d{6}$").matches(pin))
    }

    @Test
    fun getOrCreateActivePin_reusesBeforeTtlAndRefreshesAfterExpiry() {
        val (pin1, exp1) = manager.getOrCreateActivePin()
        assertEquals(fakeNowMs + MediaPairingManager.PIN_TTL_MS, exp1)

        fakeNowMs += MediaPairingManager.PIN_TTL_MS - 1
        val currentBefore = manager.currentPin()
        assertNotNull(currentBefore)
        assertEquals(pin1, currentBefore!!.first)
        assertEquals(pin1, manager.getOrCreateActivePin().first)

        // Tam 5 dk sınırında (createdAt + 300_000) süre dolmuş sayılır
        fakeNowMs += 1
        assertNull(manager.currentPin())

        val (pin2, exp2) = manager.getOrCreateActivePin()
        assertEquals(fakeNowMs + MediaPairingManager.PIN_TTL_MS, exp2)
        assertNotNull(pin2)
    }

    @Test
    fun completePairing_succeedsStoresSha256HashAndConsumesPinSingleUse() {
        val pin = manager.generatePin()
        val result = manager.completePairing(pin, "pc-uuid-1", "Is-PC")
        assertTrue(result is PairResult.Success)
        val success = result as PairResult.Success

        assertTrue(Regex("^[0-9a-f]{64}$").matches(success.token))
        assertEquals(MediaPairingManager.sha256Hex(success.token), success.device.tokenHash)
        assertFalse(
            "Plaintext token must NEVER be persisted in storage",
            storage.json.contains(success.token)
        )
        assertTrue(storage.json.contains(success.device.tokenHash))

        // Aynı PIN ikinci kez kullanılamaz (tek kullanımlık)
        val secondAttempt = manager.completePairing(pin, "pc-uuid-2", "Ev-PC")
        assertTrue(secondAttempt is PairResult.Error)
        assertEquals(MediaProtocol.ERR_INVALID_PIN, (secondAttempt as PairResult.Error).reason)

        // verifyAuth başarılı
        val authed = manager.verifyAuth("pc-uuid-1", success.token)
        assertNotNull(authed)
        assertEquals("Is-PC", authed!!.deviceName)
    }

    @Test
    fun completePairing_rejectsExpiredWrongAndBlankInputs() {
        val pin = manager.generatePin()

        // Boş device_id
        val blankId = manager.completePairing(pin, "  ", "PC")
        assertEquals(MediaProtocol.ERR_BAD_REQUEST, (blankId as PairResult.Error).reason)

        // Yanlış PIN hata döner ama geçerli PIN'i TTL bitmeden yakmaz
        val wrongPin = if (pin == "000000") "111111" else "000000"
        val wrongRes = manager.completePairing(wrongPin, "pc-1", "PC")
        assertEquals(MediaProtocol.ERR_INVALID_PIN, (wrongRes as PairResult.Error).reason)
        assertNotNull(manager.currentPin())

        // Süre dolduktan sonra eski PIN -> expired_pin
        fakeNowMs += MediaPairingManager.PIN_TTL_MS
        val expiredRes = manager.completePairing(pin, "pc-1", "PC")
        assertEquals(MediaProtocol.ERR_EXPIRED_PIN, (expiredRes as PairResult.Error).reason)
    }

    @Test
    fun rePairingSameDeviceUpdatesWithoutDuplicates() {
        val pin1 = manager.generatePin()
        val r1 = manager.completePairing(pin1, "pc-1", "Old-Name") as PairResult.Success

        val pin2 = manager.generatePin()
        val r2 = manager.completePairing(pin2, "pc-1", "New-Name") as PairResult.Success

        val devices = manager.pairedDevices()
        assertEquals(1, devices.size)
        assertEquals("New-Name", devices[0].deviceName)

        // Eski token artık geçersiz, yeni token geçerli
        assertNull(manager.verifyAuth("pc-1", r1.token))
        assertNotNull(manager.verifyAuth("pc-1", r2.token))
    }

    @Test
    fun verifyAuth_rejectsInvalidTokensAndClearSyncsAcrossInstances() {
        val pin = manager.generatePin()
        val ok = manager.completePairing(pin, "pc-1", "PC") as PairResult.Success

        assertNull(manager.verifyAuth("pc-1", ""))
        assertNull(manager.verifyAuth("pc-1", "short"))
        assertNull(manager.verifyAuth("pc-1", ok.token.uppercase()))
        assertNull(manager.verifyAuth("pc-1", "0".repeat(64)))
        assertNull(manager.verifyAuth("other-pc", ok.token))

        // İkinci yönetici örneği (ör. SettingsActivity -> MainActivity senkronizasyonu)
        val secondInstance = MediaPairingManager(storage = storage, nowMs = { fakeNowMs })
        assertEquals(1, secondInstance.pairedDevices().size)

        secondInstance.clearPairedDevices()
        assertTrue(manager.pairedDevices().isEmpty())
        assertNull(manager.verifyAuth("pc-1", ok.token))
    }

    @Test
    fun corruptedStorageJson_neverCrashes() {
        storage.json = "{broken-json"
        assertTrue(manager.pairedDevices().isEmpty())
        assertNull(manager.verifyAuth("pc-1", "a".repeat(64)))
    }

    @Test
    fun completePairing_rotatesPinAfterFiveConsecutiveFailures() {
        val initialPin = manager.generatePin()
        val wrongPin = if (initialPin == "000000") "111111" else "000000"

        // First 4 failures keep original PIN active
        repeat(MediaPairingManager.MAX_FAILED_PIN_ATTEMPTS - 1) { idx ->
            val err = manager.completePairing(wrongPin, "attacker", "PC") as PairResult.Error
            assertEquals(MediaProtocol.ERR_INVALID_PIN, err.reason)
            assertEquals(idx + 1, manager.failedPinAttempts())
            assertEquals(initialPin, manager.currentPin()?.first)
        }

        // 5th consecutive failure invalidates/rotates active PIN and resets counter
        val fifth = manager.completePairing(wrongPin, "attacker", "PC") as PairResult.Error
        assertEquals(MediaProtocol.ERR_INVALID_PIN, fifth.reason)
        assertEquals(0, manager.failedPinAttempts())
        val rotatedPin = manager.currentPin()?.first
        assertNotNull(rotatedPin)
        assertTrue(Regex("^\\d{6}$").matches(rotatedPin!!))

        // If rotated pin happened to differ, old initialPin must fail; new rotatedPin succeeds
        if (rotatedPin != initialPin) {
            val staleErr = manager.completePairing(initialPin, "legit-pc", "Legit") as PairResult.Error
            assertEquals(MediaProtocol.ERR_INVALID_PIN, staleErr.reason)
            val currentAfterStale = manager.currentPin()!!.first
            val ok = manager.completePairing(currentAfterStale, "legit-pc", "Legit")
            assertTrue(ok is PairResult.Success)
        } else {
            assertTrue(manager.completePairing(rotatedPin, "legit-pc", "Legit") is PairResult.Success)
        }
    }

    @Test
    fun pcAddedAgainReplacesItsOldMonitorEntry() {
        fun pair(id: String) = manager.completePairing(manager.generatePin(), id, "PC") as PairResult.Success
        pair("web-1")
        manager.rememberName("web-1", "laptop")
        pair("web-2")
        assertEquals(listOf("web-1"), manager.rememberName("web-2", "laptop"))
        assertEquals(listOf("web-2"), manager.pairedDevices().map { it.deviceId })
    }

    @Test
    fun eachFeatureBelongsToOnePcAndSurvivesRePairing() {
        var stored = "[]"
        var now = 1_000L
        val manager = MediaPairingManager(object : PairedDeviceStorage {
            override fun readJson() = stored
            override fun writeJson(json: String) { stored = json }
        }, { now })
        fun owners() = manager.pairedDevices().map { Triple(it.deviceId, it.work, it.homelab) }

        manager.completePairing(manager.generatePin(), "a", "Laptop")
        now += 1_000L
        manager.completePairing(manager.generatePin(), "b", "Is-PC")
        org.junit.Assert.assertEquals(listOf(Triple("a", true, true), Triple("b", false, false)), owners())

        manager.setFeature("b", PcFeature.WORK, true)
        org.junit.Assert.assertEquals(listOf(Triple("a", false, true), Triple("b", true, false)), owners())

        now += 1_000L
        manager.completePairing(manager.generatePin(), "c", "PC")
        manager.rememberName("c", "Is-PC")
        org.junit.Assert.assertEquals(listOf(Triple("a", false, true), Triple("c", true, false)), owners())
    }

    @Test
    fun recordsFromBeforeSingleOwnershipAreSplit() {
        val old = """[{"deviceId":"a","tokenHash":"x","pairedAtMs":1},{"deviceId":"b","tokenHash":"y","pairedAtMs":2}]"""
        val manager = MediaPairingManager(object : PairedDeviceStorage {
            override fun readJson() = old
            override fun writeJson(json: String) = Unit
        })
        org.junit.Assert.assertEquals(
            listOf(false to true, true to false),
            manager.pairedDevices().map { it.work to it.homelab }
        )
    }

    @Test
    fun pairedDevices_returnsCachedListUntilWriteOrExternalStorageChange() {
        val pin = manager.generatePin()
        manager.completePairing(pin, "pc-1", "Desk-PC")

        val first = manager.pairedDevices()
        val second = manager.pairedDevices()
        assertSame("Consecutive reads with unchanged JSON must reuse cached list", first, second)

        // Internal write refreshes cache immediately
        manager.setFeature("pc-1", PcFeature.WORK, false)
        val afterWrite = manager.pairedDevices()
        assertNotSame(first, afterWrite)
        assertFalse(afterWrite.single().work)
        assertSame(afterWrite, manager.pairedDevices())

        // Direct external storage modification invalidates cache on next read
        storage.json = """[{"deviceId":"pc-ext","deviceName":"Ext-PC","tokenHash":"${"a".repeat(64)}","pairedAtMs":42,"work":true,"homelab":true}]"""
        val afterExternal = manager.pairedDevices()
        assertNotSame(afterWrite, afterExternal)
        assertEquals(listOf("pc-ext"), afterExternal.map { it.deviceId })
        assertSame(afterExternal, manager.pairedDevices())

        // clearPairedDevices updates cache to emptyList
        manager.clearPairedDevices()
        val afterClear = manager.pairedDevices()
        assertTrue(afterClear.isEmpty())
        assertSame(afterClear, manager.pairedDevices())
    }

    @Test
    fun completePairing_readsStorageOncePerCall() {
        var readCount = 0
        var stored = "[]"
        val countingStorage = object : PairedDeviceStorage {
            override fun readJson(): String {
                readCount++
                return stored
            }

            override fun writeJson(json: String) {
                stored = json
            }
        }
        val m = MediaPairingManager(storage = countingStorage, nowMs = { fakeNowMs })
        val pin = m.generatePin()
        readCount = 0

        val res = m.completePairing(pin, "pc-1", "Workstation")
        assertTrue(res is PairResult.Success)
        assertEquals("completePairing must read storage only once", 1, readCount)
    }

    @Test
    fun mutualAuthProofs_verifyClientComputeServerAndDeriveSessionKey() {
        val pin = manager.generatePin()
        val paired = manager.completePairing(pin, "pc-mutual", "Mutual-PC") as PairResult.Success
        val tokenHash = MediaPairingManager.sha256Hex(paired.token)
        val clientNonce = manager.generateNonce()
        val serverNonce = manager.generateNonce()
        assertEquals(32, clientNonce.length)
        assertEquals(32, serverNonce.length)
        assertTrue(clientNonce != serverNonce)

        val clientProof = MediaPairingManager.computeClientAuthProofHex(
            tokenHash,
            "pc-mutual",
            clientNonce,
            serverNonce
        )
        val verified = manager.verifyClientAuthProof("pc-mutual", clientNonce, serverNonce, clientProof)
        assertNotNull(verified)
        assertEquals("pc-mutual", verified!!.deviceId)

        // Wrong serverNonce, wrong deviceId, or forged proof must fail
        assertNull(manager.verifyClientAuthProof("pc-mutual", clientNonce, manager.generateNonce(), clientProof))
        assertNull(manager.verifyClientAuthProof("unknown", clientNonce, serverNonce, clientProof))
        assertNull(manager.verifyClientAuthProof("pc-mutual", clientNonce, serverNonce, "0".repeat(64)))

        val serverProof = manager.computeServerAuthProof("pc-mutual", clientNonce, serverNonce)
        assertEquals(
            MediaPairingManager.computeServerAuthProofHex(tokenHash, "pc-mutual", clientNonce, serverNonce),
            serverProof
        )
        assertNull(manager.computeServerAuthProof("unknown", clientNonce, serverNonce))

        val sessionKey = manager.deriveSessionKey("pc-mutual", clientNonce, serverNonce)
        assertEquals(
            MediaPairingManager.deriveSessionKeyHex(tokenHash, "pc-mutual", clientNonce, serverNonce),
            sessionKey
        )
        assertTrue(sessionKey != clientProof && sessionKey != serverProof)
    }

    @Test
    fun crossLanguageHmacVectors_matchPythonClientContract() {
        val tokenHash = MediaPairingManager.sha256Hex("a".repeat(64))
        val deviceId = "dev-vector-1"
        val clientNonce = "11".repeat(16)
        val serverNonce = "22".repeat(16)

        val clientProof = MediaPairingManager.computeClientAuthProofHex(tokenHash, deviceId, clientNonce, serverNonce)
        val serverProof = MediaPairingManager.computeServerAuthProofHex(tokenHash, deviceId, clientNonce, serverNonce)
        val sessionKey = MediaPairingManager.deriveSessionKeyHex(tokenHash, deviceId, clientNonce, serverNonce)

        assertEquals("cc824a59265f19db4f567b112721e1c671e70ea605fb52adebfec015093df986", clientProof)
        assertEquals("aef332f2be95b7e9ffb65105ed79b25a4afc46b2190216aff8a152c0d16752af", serverProof)
        assertEquals("db3a5bb7a917da7789f81803f20c5722a579d709816aba6297e62165d237f785", sessionKey)
        assertEquals(
            "39dde98447633841c41ab307eccd7c8356e7ad5e8d359a77f36f39ef7ef169e7",
            MediaPairingManager.computeCommandMacHex(sessionKey, "cmd:1:play_pause")
        )
        assertEquals(
            "7700d8e280fa3d7cecb6ab7b99f685f68971d3be37954876e4945d5931d108ed",
            MediaPairingManager.computeCommandMacHex(sessionKey, "cmd:2:seek:15000")
        )
        assertEquals(
            "65a07dcc4467b4bc75b7852b4848c36ba8d0feced341441983432838cd963d7f",
            MediaPairingManager.computeCommandMacHex(sessionKey, "cmd:3:select_source:Spotify")
        )
        assertEquals(
            "605cbc8925fdbd547d560385e51234b00b842ebffb5715190d40b430012c2478",
            MediaPairingManager.computeCommandMacHex(sessionKey, "deck_exec:4:focus_teams")
        )
    }
}
