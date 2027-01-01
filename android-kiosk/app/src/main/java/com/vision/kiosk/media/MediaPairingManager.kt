package com.vision.kiosk.media

import com.vision.kiosk.data.VisionPrefs
import com.vision.kiosk.model.PairResult
import com.vision.kiosk.model.PairedMediaDevice
import com.vision.kiosk.model.PcFeature
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Eşleşmiş medya cihazlarının ham JSON kalıcılık arayüzü.
 * Üretimde [PrefsPairedDeviceStorage], JVM testlerinde bellek içi sahte kullanılır.
 */
interface PairedDeviceStorage {
    fun readJson(): String
    fun writeJson(json: String)
}

/** `VisionPrefs.pairedMediaDevicesJson` üzerinden kalıcı depolama sağlar. */
class PrefsPairedDeviceStorage(private val prefs: VisionPrefs) : PairedDeviceStorage {
    override fun readJson(): String = prefs.pairedMediaDevicesJson
    override fun writeJson(json: String) {
        prefs.pairedMediaDevicesJson = json
    }
}

/**
 * 6 haneli tek kullanımlık PIN üretimi (5 dk TTL), 64-hex token oluşturma,
 * SHA-256 özet saklama ve sabit zamanlı (`MessageDigest.isEqual`) kimlik doğrulama yöneticisi.
 *
 * Saf Kotlin sınıfıdır (`android.*` bağımlılığı yoktur).
 */
class MediaPairingManager(
    private val storage: PairedDeviceStorage,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val random: SecureRandom = SecureRandom()
) {
    constructor(prefs: VisionPrefs) : this(PrefsPairedDeviceStorage(prefs))

    private val lock = Any()
    private var activePin: String? = null
    private var pinExpiresAtMs: Long = 0L
    private var pinExpiredFlag: Boolean = false
    private var failedPinAttemptsCount: Int = 0
    private var cachedRawJson: String? = null
    private var cachedDevices: List<PairedMediaDevice> = emptyList()

    fun failedPinAttempts(): Int = synchronized(lock) { failedPinAttemptsCount }

    fun generatePin(): String = synchronized(lock) {
        rotatePinLocked()
    }

    private fun rotatePinLocked(): String {
        val number = random.nextInt(1_000_000)
        val pin = "%06d".format(Locale.US, number)
        activePin = pin
        pinExpiresAtMs = nowMs() + PIN_TTL_MS
        pinExpiredFlag = false
        failedPinAttemptsCount = 0
        return pin
    }

    /** Etkin ve süresi dolmamış PIN ile bitiş zamanını döner; yoksa `null`. */
    fun currentPin(): Pair<String, Long>? = synchronized(lock) {
        val pin = activePin ?: return@synchronized null
        if (nowMs() >= pinExpiresAtMs) {
            activePin = null
            pinExpiresAtMs = 0L
            pinExpiredFlag = true
            return@synchronized null
        }
        pin to pinExpiresAtMs
    }

    /** Geçerli PIN varsa onu döner, yoksa veya süresi dolduysa yenisini üretir. */
    fun getOrCreateActivePin(): Pair<String, Long> = synchronized(lock) {
        currentPin()?.let { return@synchronized it }
        val pin = generatePin()
        pin to pinExpiresAtMs
    }

    fun completePairing(pin: String, deviceId: String, deviceName: String): PairResult = synchronized(lock) {
        val cleanId = deviceId.trim()
        if (cleanId.isEmpty()) {
            return@synchronized PairResult.Error(MediaProtocol.ERR_BAD_REQUEST)
        }

        consumePinLocked(pin)?.let { return@synchronized PairResult.Error(it) }
        val now = nowMs()

        val tokenBytes = ByteArray(TOKEN_BYTES)
        random.nextBytes(tokenBytes)
        val token = toHex(tokenBytes)
        val tokenHash = sha256Hex(token)

        val cleanName = deviceName.trim().ifEmpty { cleanId }
        val existing = readDevicesLocked()
        val previous = existing.firstOrNull { it.deviceId == cleanId }
        val device = PairedMediaDevice(
            // Yeni bilgisayar yalnız henüz hiçbirinde açık olmayan özellikleri alır.
            work = previous?.work ?: existing.none { it.work },
            homelab = previous?.homelab ?: existing.none { it.homelab },
            deviceId = cleanId,
            deviceName = cleanName,
            tokenHash = tokenHash,
            pairedAtMs = now
        )

        // Eşleşen her PC tam bağlı kalır; medyanın hangisinde olacağını kullanıcı seçer.
        val others = existing
            .filter { it.deviceId != cleanId }
            .takeLast(MAX_DEVICES - 1)
        writeDevicesLocked(others + device)
        PairResult.Success(device, token)
    }

    /** PIN doğruysa tüketir ve null döner; değilse hata kodunu döner. */
    private fun consumePinLocked(pin: String): String? {
        val now = nowMs()
        val current = activePin
        if (current != null && now >= pinExpiresAtMs) {
            activePin = null
            pinExpiresAtMs = 0L
            pinExpiredFlag = true
            return MediaProtocol.ERR_EXPIRED_PIN
        }
        if (current == null) {
            val reason = if (pinExpiredFlag) MediaProtocol.ERR_EXPIRED_PIN else MediaProtocol.ERR_INVALID_PIN
            return reason
        }

        val normalizedPin = pin.trim()
        val matches = PIN_REGEX.matches(normalizedPin) &&
            MessageDigest.isEqual(
                normalizedPin.toByteArray(Charsets.UTF_8),
                current.toByteArray(Charsets.UTF_8)
            )
        if (!matches) {
            failedPinAttemptsCount++
            if (failedPinAttemptsCount >= MAX_FAILED_PIN_ATTEMPTS) {
                // Brute-force koruması: 5 ardışık hatalı denemede PIN otomatik yenilenir.
                rotatePinLocked()
            }
            return MediaProtocol.ERR_INVALID_PIN
        }

        // Başarılı eşleşmede PIN tek kullanımlık olarak hemen geçersiz kılınır.
        activePin = null
        pinExpiresAtMs = 0L
        pinExpiredFlag = false
        failedPinAttemptsCount = 0
        return null
    }

    fun verifyAuth(deviceId: String, token: String): PairedMediaDevice? = synchronized(lock) {
        val cleanId = deviceId.trim()
        if (cleanId.isEmpty() || !HEX_64_REGEX.matches(token)) {
            return@synchronized null
        }
        val device = readDevicesLocked().firstOrNull { it.deviceId == cleanId } ?: return@synchronized null
        val storedHash = device.tokenHash.lowercase(Locale.US)
        if (!HEX_64_REGEX.matches(storedHash)) {
            return@synchronized null
        }
        val candidateHash = sha256Hex(token)
        val valid = MessageDigest.isEqual(
            candidateHash.toByteArray(Charsets.US_ASCII),
            storedHash.toByteArray(Charsets.US_ASCII)
        )
        if (valid) device else null
    }

    /** Tek kullanımlık 128-bit (32 hex) bağlantı nonce değeri üretir. */
    fun generateNonce(): String = synchronized(lock) {
        val bytes = ByteArray(NONCE_BYTES)
        random.nextBytes(bytes)
        toHex(bytes)
    }

    /**
     * İstemcinin gönderdiği çift yönlü HMAC kanıtını sabit zamanlı olarak doğrular:
     * `HMAC-SHA256(tokenHash, "client:" + deviceId + ":" + clientNonce + ":" + serverNonce)`.
     */
    fun verifyClientAuthProof(
        deviceId: String,
        clientNonce: String,
        serverNonce: String,
        proof: String
    ): PairedMediaDevice? = synchronized(lock) {
        val cleanId = deviceId.trim()
        val cleanClientNonce = clientNonce.trim()
        val cleanServerNonce = serverNonce.trim()
        val cleanProof = proof.trim().lowercase(Locale.US)
        if (
            cleanId.isEmpty() ||
            cleanClientNonce.length !in MIN_NONCE_LENGTH..MAX_NONCE_LENGTH ||
            cleanServerNonce.length !in MIN_NONCE_LENGTH..MAX_NONCE_LENGTH ||
            !HEX_64_REGEX.matches(cleanProof)
        ) {
            return@synchronized null
        }
        val device = readDevicesLocked().firstOrNull { it.deviceId == cleanId } ?: return@synchronized null
        val storedHash = device.tokenHash.lowercase(Locale.US)
        if (!HEX_64_REGEX.matches(storedHash)) {
            return@synchronized null
        }
        val expected = computeClientAuthProofHex(storedHash, cleanId, cleanClientNonce, cleanServerNonce)
        val valid = MessageDigest.isEqual(
            cleanProof.toByteArray(Charsets.US_ASCII),
            expected.toByteArray(Charsets.US_ASCII)
        )
        if (valid) device else null
    }

    /**
     * Doğrulanmış istemciye dönülecek sunucu kimlik kanıtını üretir:
     * `HMAC-SHA256(tokenHash, "server:" + deviceId + ":" + clientNonce + ":" + serverNonce)`.
     */
    fun computeServerAuthProof(
        deviceId: String,
        clientNonce: String,
        serverNonce: String
    ): String? = synchronized(lock) {
        val cleanId = deviceId.trim()
        val cleanClientNonce = clientNonce.trim()
        val cleanServerNonce = serverNonce.trim()
        if (
            cleanId.isEmpty() ||
            cleanClientNonce.length !in MIN_NONCE_LENGTH..MAX_NONCE_LENGTH ||
            cleanServerNonce.length !in MIN_NONCE_LENGTH..MAX_NONCE_LENGTH
        ) {
            return@synchronized null
        }
        val device = readDevicesLocked().firstOrNull { it.deviceId == cleanId } ?: return@synchronized null
        val storedHash = device.tokenHash.lowercase(Locale.US)
        if (!HEX_64_REGEX.matches(storedHash)) {
            return@synchronized null
        }
        computeServerAuthProofHex(storedHash, cleanId, cleanClientNonce, cleanServerNonce)
    }

    /**
     * Oturum içi hassas komut çerçevelerini (`cmd`, `deck_exec`) imzalamak için
     * bağlantıya özgü oturum anahtarı türetir.
     */
    fun deriveSessionKey(
        deviceId: String,
        clientNonce: String,
        serverNonce: String
    ): String? = synchronized(lock) {
        val cleanId = deviceId.trim()
        val cleanClientNonce = clientNonce.trim()
        val cleanServerNonce = serverNonce.trim()
        if (
            cleanId.isEmpty() ||
            cleanClientNonce.length !in MIN_NONCE_LENGTH..MAX_NONCE_LENGTH ||
            cleanServerNonce.length !in MIN_NONCE_LENGTH..MAX_NONCE_LENGTH
        ) {
            return@synchronized null
        }
        val device = readDevicesLocked().firstOrNull { it.deviceId == cleanId } ?: return@synchronized null
        val storedHash = device.tokenHash.lowercase(Locale.US)
        if (!HEX_64_REGEX.matches(storedHash)) {
            return@synchronized null
        }
        deriveSessionKeyHex(storedHash, cleanId, cleanClientNonce, cleanServerNonce)
    }

    fun pairedDevices(): List<PairedMediaDevice> = synchronized(lock) {
        readDevicesLocked()
    }

    /** Kimlik doğrulayan bilgisayarın adını saklar; aynı adlı eski kayıtları siler ve döner. */
    fun rememberName(deviceId: String, name: String): List<String> = synchronized(lock) {
        val clean = name.trim()
        if (clean.isEmpty()) return@synchronized emptyList()
        val devices = readDevicesLocked()
        val self = devices.firstOrNull { it.deviceId == deviceId } ?: return@synchronized emptyList()
        // Yalnızca daha eski eşleşmeler silinir; aktif kayıt asla düşmez.
        val stale = devices.filter {
            it.deviceId != deviceId && it.deviceName == clean && it.pairedAtMs <= self.pairedAtMs
        }
        // Aynı bilgisayar yeniden eşleşirse açık özellikleri korunur.
        val work = self.work || stale.any { it.work }
        val homelab = self.homelab || stale.any { it.homelab }
        val staleIds = stale.map { it.deviceId }
        if (staleIds.isNotEmpty() || self.deviceName != clean) {
            writeDevicesLocked(
                devices.filterNot { it.deviceId in staleIds }
                    .map { if (it.deviceId == deviceId) it.copy(deviceName = clean, work = work, homelab = homelab) else it }
            )
        }
        staleIds
    }

    fun hasFeature(deviceId: String, feature: PcFeature): Boolean = synchronized(lock) {
        readDevicesLocked().any { it.deviceId == deviceId && it.has(feature) }
    }

    /** Açılan özellik öteki bilgisayarlarda kapanır. Durumu değişen bilgisayarları döner. */
    fun setFeature(deviceId: String, feature: PcFeature, on: Boolean): List<String> = synchronized(lock) {
        val before = readDevicesLocked()
        if (before.none { it.deviceId == deviceId }) return@synchronized emptyList()
        val after = before.map {
            val value = if (it.deviceId == deviceId) on else it.has(feature) && !on
            if (feature == PcFeature.WORK) it.copy(work = value) else it.copy(homelab = value)
        }
        writeDevicesLocked(after)
        after.filterIndexed { i, device -> device != before[i] }.map { it.deviceId }
    }

    private fun PairedMediaDevice.has(feature: PcFeature) =
        if (feature == PcFeature.WORK) work else homelab

    fun removeDevice(deviceId: String) {
        synchronized(lock) {
            writeDevicesLocked(readDevicesLocked().filterNot { it.deviceId == deviceId })
        }
    }

    fun clearPairedDevices() {
        synchronized(lock) {
            storage.writeJson("[]")
            cachedRawJson = "[]"
            cachedDevices = emptyList()
        }
    }

    private fun readDevicesLocked(): List<PairedMediaDevice> {
        val raw = storage.readJson()
        if (raw == cachedRawJson) return cachedDevices
        val parsed = if (raw.isBlank()) {
            emptyList()
        } else {
            try {
                val arr = JSONArray(raw)
                val result = ArrayList<PairedMediaDevice>(arr.length())
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = if (!obj.has("deviceId") || obj.isNull("deviceId")) "" else (obj.opt("deviceId") as? String ?: "")
                    val name = if (!obj.has("deviceName") || obj.isNull("deviceName")) "" else (obj.opt("deviceName") as? String ?: "")
                    val hash = if (!obj.has("tokenHash") || obj.isNull("tokenHash")) "" else (obj.opt("tokenHash") as? String ?: "")
                    val pairedAt = obj.optLong("pairedAtMs", 0L)
                    if (id.isNotBlank() && hash.isNotBlank()) {
                        result.add(
                            PairedMediaDevice(
                                deviceId = id,
                                deviceName = name.ifBlank { id },
                                tokenHash = hash,
                                pairedAtMs = pairedAt,
                                // 2.18.0 "role" yazıyordu; ondan öncekilerde her şey açıktı.
                                work = obj.optBoolean("work", obj.optString("role") != "HOMELAB"),
                                homelab = obj.optBoolean("homelab", obj.optString("role") != "WORK")
                            )
                        )
                    }
                }
                singleOwner(result)
            } catch (_: Exception) {
                emptyList()
            }
        }
        cachedRawJson = raw
        cachedDevices = parsed
        return parsed
    }

    /**
     * Eski kayıtlarda bir özellik birden çok bilgisayarda açık olabilir. Yalnız o özelliğe ayrılmış
     * olan kazanır; yoksa iş son eşleşene, homelab ilk eşleşene kalır.
     */
    private fun singleOwner(devices: List<PairedMediaDevice>): List<PairedMediaDevice> {
        val work = devices.filter { it.work }.let { own ->
            own.lastOrNull { !it.homelab } ?: own.maxByOrNull { it.pairedAtMs }
        }
        val homelab = devices.filter { it.homelab }.let { own ->
            own.firstOrNull { !it.work } ?: own.minByOrNull { it.pairedAtMs }
        }
        return devices.map {
            it.copy(work = it.deviceId == work?.deviceId, homelab = it.deviceId == homelab?.deviceId)
        }
    }

    private fun writeDevicesLocked(devices: List<PairedMediaDevice>) {
        val normalized = singleOwner(devices)
        val arr = JSONArray()
        for (d in normalized) {
            arr.put(
                JSONObject()
                    .put("deviceId", d.deviceId)
                    .put("deviceName", d.deviceName)
                    .put("tokenHash", d.tokenHash)
                    .put("pairedAtMs", d.pairedAtMs)
                    .put("work", d.work)
                    .put("homelab", d.homelab)
            )
        }
        val raw = arr.toString()
        storage.writeJson(raw)
        cachedRawJson = raw
        cachedDevices = normalized
    }

    companion object {
        const val PIN_TTL_MS = 5 * 60 * 1000L // 300_000 ms
        const val MAX_FAILED_PIN_ATTEMPTS = 5
        const val TOKEN_BYTES = 32 // 64 hex karakter
        const val NONCE_BYTES = 16 // 32 hex karakter
        const val MAX_DEVICES = 6
        const val MIN_NONCE_LENGTH = 16
        const val MAX_NONCE_LENGTH = 128
        private val PIN_REGEX = Regex("^\\d{6}$")
        private val HEX_64_REGEX = Regex("^[0-9a-f]{64}$")
        private val HEX_CHARS = "0123456789abcdef".toCharArray()

        fun sha256Hex(input: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
            return toHex(digest)
        }

        fun hmacSha256Hex(key: String, message: String): String {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(key.toByteArray(Charsets.UTF_8), "HmacSHA256"))
            return toHex(mac.doFinal(message.toByteArray(Charsets.UTF_8)))
        }

        fun computeClientAuthProofHex(
            tokenHash: String,
            deviceId: String,
            clientNonce: String,
            serverNonce: String
        ): String = hmacSha256Hex(
            tokenHash.lowercase(Locale.US),
            "client:${deviceId.trim()}:${clientNonce.trim()}:${serverNonce.trim()}"
        )

        fun computeServerAuthProofHex(
            tokenHash: String,
            deviceId: String,
            clientNonce: String,
            serverNonce: String
        ): String = hmacSha256Hex(
            tokenHash.lowercase(Locale.US),
            "server:${deviceId.trim()}:${clientNonce.trim()}:${serverNonce.trim()}"
        )

        fun deriveSessionKeyHex(
            tokenHash: String,
            deviceId: String,
            clientNonce: String,
            serverNonce: String
        ): String = hmacSha256Hex(
            tokenHash.lowercase(Locale.US),
            "session:${deviceId.trim()}:${clientNonce.trim()}:${serverNonce.trim()}"
        )

        fun computeCommandMacHex(sessionKey: String, canonicalPayload: String): String =
            hmacSha256Hex(sessionKey.lowercase(Locale.US), canonicalPayload)

        private fun toHex(bytes: ByteArray): String {
            val chars = CharArray(bytes.size * 2)
            for (i in bytes.indices) {
                val v = bytes[i].toInt() and 0xFF
                chars[i * 2] = HEX_CHARS[v ushr 4]
                chars[i * 2 + 1] = HEX_CHARS[v and 0x0F]
            }
            return String(chars)
        }
    }
}
