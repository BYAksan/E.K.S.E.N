package com.vision.kiosk.media

import com.vision.kiosk.model.MediaCommand
import com.vision.kiosk.model.MediaKind
import com.vision.kiosk.model.MediaPlaybackStatus
import com.vision.kiosk.model.MediaState
import com.vision.kiosk.model.AgentState
import com.vision.kiosk.model.PcAgent
import com.vision.kiosk.model.PcHostStats
import com.vision.kiosk.model.PcPresence
import com.vision.kiosk.model.WorkNotificationItem
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Tablet <-> PC medya ajanı arasındaki UTF-8 NDJSON v2.1 protokolü.
 * Saf Kotlin sınıfıdır (`android.*` bağımlılığı yoktur; JVM birim testlerinde doğrudan çalışır).
 */
object MediaProtocol {

    const val MAX_LINE_BYTES = 393_216 // 384 KB
    const val PROTO_VERSION = 3
    private const val MAX_SOURCES = 6
    const val MAX_ART_B64_BYTES = 262_144 // 256 KB
    const val DEFAULT_PORT = 8765
    const val PING_INTERVAL_MS = 15_000L
    const val INACTIVITY_TIMEOUT_MS = 30_000L

    const val ERR_INVALID_PIN = "invalid_pin"
    const val ERR_EXPIRED_PIN = "expired_pin"
    const val ERR_UNAUTHORIZED = "unauthorized"
    const val ERR_BAD_REQUEST = "bad_request"

    private const val ASPECT_SQUARE = "1:1"
    private const val ASPECT_WIDE = "16:9"

    sealed class MediaMessage {
        data class PairRequest(
            val pin: String,
            val deviceId: String,
            val deviceName: String
        ) : MediaMessage()

        data class PairedResponse(val token: String) : MediaMessage()

        data class AuthRequest(
            val deviceId: String,
            val deviceName: String,
            val token: String = "",
            /** Ajan "roles" iletisini anlıyor: kapalı rolün verisini hiç göndermiyor. */
            val supportsRoles: Boolean = false,
            val proof: String = "",
            val proto: Int = PROTO_VERSION
        ) : MediaMessage()

        data class AuthChallenge(
            val deviceId: String,
            val clientNonce: String,
            val proto: Int = PROTO_VERSION
        ) : MediaMessage()

        data class AuthChallengeResp(
            val clientNonce: String,
            val serverNonce: String,
            val proto: Int = PROTO_VERSION
        ) : MediaMessage()

        data class AuthOk(
            val clientNonce: String,
            val serverNonce: String,
            val proof: String,
            val proto: Int = PROTO_VERSION
        ) : MediaMessage()

        data class StateUpdate(val state: MediaState) : MediaMessage()

        data class CommandMessage(
            val action: MediaCommand,
            val seq: Long? = null,
            val mac: String? = null
        ) : MediaMessage()

        data class SeekCommandMessage(
            val positionMs: Long,
            val seq: Long? = null,
            val mac: String? = null
        ) : MediaMessage()

        data class SelectSourceMessage(
            val source: String,
            val seq: Long? = null,
            val mac: String? = null
        ) : MediaMessage()

        data class HostStatsMessage(
            val stats: PcHostStats
        ) : MediaMessage()

        data class AgentsMessage(val items: List<PcAgent>) : MediaMessage()

        data class PresenceMessage(
            val presence: PcPresence
        ) : MediaMessage()

        data class DeckExecMessage(
            val buttonId: String,
            val seq: Long? = null,
            val mac: String? = null
        ) : MediaMessage()

        /** PC'deki Teams'in okunmamış sayısı; [read] sayı sıfıra indiğinde doğrudur. */
        data class TeamsUnreadMessage(val count: Int, val read: Boolean) : MediaMessage()

        data class WorkNotificationsMessage(
            val items: List<WorkNotificationItem>
        ) : MediaMessage()

        /** Eski PC ajanlarının hâlâ gönderdiği, artık kullanılmayan kareler; bağlantı kopmasın diye kabul edilir. */
        data object Ignored : MediaMessage()

        data object Ping : MediaMessage()

        data object Pong : MediaMessage()

        data class ErrorMessage(val reason: String) : MediaMessage()
    }

    sealed class ParseResult {
        data class Ok(val message: MediaMessage) : ParseResult()
        data class Error(
            val reason: String,
            val detail: String,
            val shouldCloseConnection: Boolean = false
        ) : ParseResult()
    }

    private class InvalidFieldTypeException(message: String) : RuntimeException(message)

    fun parseLine(rawLine: String): ParseResult {
        val line = rawLine.removeSuffix("\n").removeSuffix("\r")
        if (line.contains('\n') || line.contains('\r')) {
            return ParseResult.Error(
                ERR_BAD_REQUEST,
                "Embedded newline is not permitted in NDJSON",
                shouldCloseConnection = true
            )
        }
        if (line.toByteArray(Charsets.UTF_8).size > MAX_LINE_BYTES) {
            return ParseResult.Error(
                ERR_BAD_REQUEST,
                "Line exceeds $MAX_LINE_BYTES UTF-8 bytes",
                shouldCloseConnection = true
            )
        }
        if (line.isBlank()) {
            return ParseResult.Error(ERR_BAD_REQUEST, "Empty NDJSON line")
        }

        val obj = try {
            JSONObject(line)
        } catch (e: JSONException) {
            return ParseResult.Error(ERR_BAD_REQUEST, "Invalid JSON: ${e.message}")
        }

        return try {
            val type = optStrictString(obj, "type")
                ?: return ParseResult.Error(ERR_BAD_REQUEST, "Missing message type")

            when (type) {
                "pair" -> parsePair(obj)
                "paired" -> parsePaired(obj)
                "auth" -> parseAuth(obj)
                "auth_challenge" -> parseAuthChallenge(obj)
                "auth_challenge_resp" -> parseAuthChallengeResp(obj)
                "auth_ok" -> parseAuthOk(obj)
                "state" -> parseState(obj)
                "cmd" -> parseCommand(obj)
                "deck_config", "deck_state", "deck_result" -> ParseResult.Ok(MediaMessage.Ignored)
                "presence" -> parsePresence(obj)
                "host_stats" -> parseHostStats(obj)
                "agents" -> parseAgents(obj)
                "deck_exec" -> parseDeckExec(obj)
                "work_notifications" -> parseWorkNotifications(obj)
                "teams_unread" -> ParseResult.Ok(
                    MediaMessage.TeamsUnreadMessage(obj.optInt("count"), obj.optBoolean("read"))
                )
                "ping" -> ParseResult.Ok(MediaMessage.Ping)
                "pong" -> ParseResult.Ok(MediaMessage.Pong)
                "error" -> parseError(obj)
                else -> ParseResult.Error(ERR_BAD_REQUEST, "Unknown message type: $type")
            }
        } catch (e: InvalidFieldTypeException) {
            ParseResult.Error(ERR_BAD_REQUEST, e.message ?: "Invalid field type")
        }
    }

    private fun parsePair(obj: JSONObject): ParseResult {
        val pin = optStrictString(obj, "pin")?.trim().orEmpty()
        val deviceId = optStrictString(obj, "device_id")?.trim().orEmpty()
        val deviceName = optOptionalString(obj, "device_name", "").trim()
        if (pin.isEmpty() || deviceId.isEmpty()) {
            return ParseResult.Error(ERR_BAD_REQUEST, "pair requires pin and device_id")
        }
        return ParseResult.Ok(MediaMessage.PairRequest(pin, deviceId, deviceName))
    }

    private fun parsePaired(obj: JSONObject): ParseResult {
        val token = optStrictString(obj, "token")?.trim().orEmpty()
        if (token.isEmpty()) {
            return ParseResult.Error(ERR_BAD_REQUEST, "paired requires token")
        }
        return ParseResult.Ok(MediaMessage.PairedResponse(token))
    }

    private fun parseAuth(obj: JSONObject): ParseResult {
        val deviceId = optStrictString(obj, "device_id")?.trim().orEmpty()
        val proof = optStrictString(obj, "proof")?.trim().orEmpty()
        val token = optStrictString(obj, "token")?.trim().orEmpty()
        val deviceName = optOptionalString(obj, "device_name", "").trim()
        val proto = optStrictLong(obj, "proto")?.toInt() ?: PROTO_VERSION
        if (deviceId.isEmpty() || (proof.isEmpty() && token.isEmpty())) {
            return ParseResult.Error(ERR_BAD_REQUEST, "auth requires device_id and proof")
        }
        return ParseResult.Ok(
            MediaMessage.AuthRequest(
                deviceId = deviceId,
                deviceName = deviceName,
                token = token,
                supportsRoles = obj.optBoolean("roles", false),
                proof = proof,
                proto = proto
            )
        )
    }

    private fun parseAuthChallenge(obj: JSONObject): ParseResult {
        val deviceId = optStrictString(obj, "device_id")?.trim().orEmpty()
        val clientNonce = optStrictString(obj, "client_nonce")?.trim().orEmpty()
        val proto = optStrictLong(obj, "proto")?.toInt() ?: PROTO_VERSION
        if (deviceId.isEmpty() || clientNonce.isEmpty()) {
            return ParseResult.Error(ERR_BAD_REQUEST, "auth_challenge requires device_id and client_nonce")
        }
        return ParseResult.Ok(MediaMessage.AuthChallenge(deviceId, clientNonce, proto))
    }

    private fun parseAuthChallengeResp(obj: JSONObject): ParseResult {
        val clientNonce = optStrictString(obj, "client_nonce")?.trim().orEmpty()
        val serverNonce = optStrictString(obj, "server_nonce")?.trim().orEmpty()
        val proto = optStrictLong(obj, "proto")?.toInt() ?: PROTO_VERSION
        if (clientNonce.isEmpty() || serverNonce.isEmpty()) {
            return ParseResult.Error(ERR_BAD_REQUEST, "auth_challenge_resp requires client_nonce and server_nonce")
        }
        return ParseResult.Ok(MediaMessage.AuthChallengeResp(clientNonce, serverNonce, proto))
    }

    private fun parseAuthOk(obj: JSONObject): ParseResult {
        val clientNonce = optStrictString(obj, "client_nonce")?.trim().orEmpty()
        val serverNonce = optStrictString(obj, "server_nonce")?.trim().orEmpty()
        val proof = optStrictString(obj, "proof")?.trim().orEmpty()
        val proto = optStrictLong(obj, "proto")?.toInt() ?: PROTO_VERSION
        if (clientNonce.isEmpty() || serverNonce.isEmpty() || proof.isEmpty()) {
            return ParseResult.Error(ERR_BAD_REQUEST, "auth_ok requires client_nonce, server_nonce and proof")
        }
        return ParseResult.Ok(MediaMessage.AuthOk(clientNonce, serverNonce, proof, proto))
    }

    private fun parseState(obj: JSONObject): ParseResult {
        val status = MediaPlaybackStatus.fromWire(optStrictString(obj, "status"))
            ?: return ParseResult.Error(ERR_BAD_REQUEST, "Invalid or missing status")
        val mediaKind = MediaKind.fromWire(optStrictString(obj, "media_kind"))
            ?: return ParseResult.Error(ERR_BAD_REQUEST, "Invalid or missing media_kind")

        val rawAspect = optStrictString(obj, "aspect")
        val aspect = when (rawAspect) {
            null -> if (mediaKind == MediaKind.VIDEO) ASPECT_WIDE else ASPECT_SQUARE
            ASPECT_SQUARE, ASPECT_WIDE -> rawAspect
            else -> return ParseResult.Error(ERR_BAD_REQUEST, "Invalid aspect: $rawAspect")
        }

        val app = optOptionalString(obj, "app", "")
        val title = optOptionalString(obj, "title", "")
        val artist = optOptionalString(obj, "artist", "")
        val artHash = optOptionalString(obj, "art_hash", "")
        val rawArtB64 = optStrictString(obj, "art_b64")
        val positionMs = optNonNegativeLong(obj, "position_ms")
        val durationMs = optNonNegativeLong(obj, "duration_ms")

        if (rawArtB64 != null && rawArtB64.toByteArray(Charsets.UTF_8).size > MAX_ART_B64_BYTES) {
            return ParseResult.Error(
                ERR_BAD_REQUEST,
                "art_b64 exceeds $MAX_ART_B64_BYTES UTF-8 bytes",
                shouldCloseConnection = true
            )
        }

        val normalizedArt = if (artHash.isEmpty() || rawArtB64.isNullOrEmpty()) null else rawArtB64

        return ParseResult.Ok(
            MediaMessage.StateUpdate(
                MediaState(
                    status = status,
                    mediaKind = mediaKind,
                    aspect = aspect,
                    app = app,
                    title = title,
                    artist = artist,
                    artHash = artHash,
                    artBase64 = normalizedArt,
                    positionMs = positionMs,
                    durationMs = durationMs,
                    sources = obj.optJSONArray("sources")?.let { arr ->
                        (0 until minOf(arr.length(), MAX_SOURCES))
                            .map { arr.optString(it).trim().take(40) }
                            .filter { it.isNotEmpty() }
                    }.orEmpty()
                )
            )
        )
    }

    private fun parseCommand(obj: JSONObject): ParseResult {
        val rawAction = optStrictString(obj, "action")
        val seq = optStrictLong(obj, "seq")
        val mac = optStrictString(obj, "mac")?.trim()?.ifEmpty { null }
        if (rawAction == "seek") {
            val pos = optStrictLong(obj, "position_ms")
                ?: return ParseResult.Error(ERR_BAD_REQUEST, "seek requires numeric position_ms")
            return ParseResult.Ok(MediaMessage.SeekCommandMessage(pos.coerceAtLeast(0L), seq, mac))
        }
        if (rawAction == "select_source") {
            val source = optOptionalString(obj, "source", "").trim()
            if (source.isEmpty()) return ParseResult.Error(ERR_BAD_REQUEST, "select_source requires source")
            return ParseResult.Ok(MediaMessage.SelectSourceMessage(source.take(40), seq, mac))
        }
        val action = MediaCommand.fromAction(rawAction)
            ?: return ParseResult.Error(ERR_BAD_REQUEST, "Invalid or missing command action")
        return ParseResult.Ok(MediaMessage.CommandMessage(action, seq, mac))
    }

    private fun parseHostStats(obj: JSONObject): ParseResult {
        val cpu = obj.optDouble("cpu_percent")
        val disk = obj.optDouble("disk_used_percent")
        val total = obj.optInt("ram_total_mb")
        if (cpu.isNaN() || disk.isNaN() || total <= 0) {
            return ParseResult.Error(ERR_BAD_REQUEST, "host_stats requires cpu, ram and disk")
        }
        return ParseResult.Ok(
            MediaMessage.HostStatsMessage(
                PcHostStats(
                    cpuPercent = cpu.coerceIn(0.0, 100.0),
                    ramUsedMb = obj.optInt("ram_used_mb").coerceIn(0, total),
                    ramTotalMb = total,
                    diskUsedPercent = disk.coerceIn(0.0, 100.0),
                    uptimeHours = obj.optDouble("uptime_hours", 0.0).coerceAtLeast(0.0),
                    batteryPercent = obj.optInt("battery_percent", -1).takeIf { it in 0..100 },
                    charging = obj.optBoolean("charging")
                )
            )
        )
    }

    private fun parseAgents(obj: JSONObject): ParseResult {
        val arr = obj.optJSONArray("items")
            ?: return ParseResult.Error(ERR_BAD_REQUEST, "agents requires items array")
        val items = (0 until minOf(arr.length(), 20)).mapNotNull { i ->
            val item = arr.optJSONObject(i) ?: return@mapNotNull null
            val state = AgentState.entries.find { it.name.equals(item.optString("state"), ignoreCase = true) }
                ?: return@mapNotNull null
            val left = item.optLong("left", 0L)
            PcAgent(
                app = item.optString("app").take(24),
                title = item.optString("title").take(80),
                state = state,
                removeAtMs = if (left > 0) System.currentTimeMillis() + left * 1000 else null,
                // Yalnız Claude'un kendi adresi açılır; başka bir bağlantı kabul edilmez.
                url = item.optString("url").takeIf { it.startsWith("https://claude.ai/code/") }?.take(200).orEmpty()
            )
        }
        return ParseResult.Ok(MediaMessage.AgentsMessage(items))
    }

    private fun parsePresence(obj: JSONObject): ParseResult {
        val inMeeting = optStrictBoolean(obj, "in_meeting")
            ?: return ParseResult.Error(ERR_BAD_REQUEST, "presence requires boolean in_meeting")
        val micActive = optStrictBoolean(obj, "mic_active") ?: inMeeting
        val app = optOptionalString(obj, "app", "").trim()
        return ParseResult.Ok(
            MediaMessage.PresenceMessage(
                PcPresence(
                    inMeeting = inMeeting,
                    micActive = micActive,
                    app = app
                )
            )
        )
    }

    private fun parseDeckExec(obj: JSONObject): ParseResult {
        val buttonId = optStrictString(obj, "button_id")?.trim().orEmpty()
        if (buttonId.isEmpty()) {
            return ParseResult.Error(ERR_BAD_REQUEST, "deck_exec requires button_id")
        }
        val seq = optStrictLong(obj, "seq")
        val mac = optStrictString(obj, "mac")?.trim()?.ifEmpty { null }
        return ParseResult.Ok(MediaMessage.DeckExecMessage(buttonId, seq, mac))
    }

    private fun parseWorkNotifications(obj: JSONObject): ParseResult {
        val rawItems = obj.opt("items")
            ?: return ParseResult.Error(ERR_BAD_REQUEST, "work_notifications requires items array")
        val arr = rawItems as? JSONArray
            ?: return ParseResult.Error(ERR_BAD_REQUEST, "Field 'items' must be an array")

        val items = ArrayList<WorkNotificationItem>(arr.length())
        for (i in 0 until arr.length()) {
            val item = arr.opt(i) as? JSONObject
                ?: return ParseResult.Error(ERR_BAD_REQUEST, "items[$i] must be an object")
            val id = optStrictString(item, "id")?.trim().orEmpty()
            val app = optOptionalString(item, "app", "").trim()
            val title = optOptionalString(item, "title", "")
            val body = optOptionalString(item, "body", "")
            val timestamp = optOptionalString(item, "timestamp", "")
            val focusButtonId = optStrictString(item, "focus_button_id")?.trim()?.ifEmpty { null }
            if (id.isEmpty()) {
                return ParseResult.Error(ERR_BAD_REQUEST, "items[$i] requires id")
            }
            items.add(
                WorkNotificationItem(
                    id = id,
                    deviceId = "",
                    deviceName = "",
                    app = app,
                    title = title,
                    body = body,
                    timestamp = timestamp,
                    focusButtonId = focusButtonId
                )
            )
        }
        return ParseResult.Ok(MediaMessage.WorkNotificationsMessage(items))
    }

    private fun parseError(obj: JSONObject): ParseResult {
        val reason = optStrictString(obj, "reason")?.trim().orEmpty()
        if (reason.isEmpty()) {
            return ParseResult.Error(ERR_BAD_REQUEST, "error requires reason")
        }
        return ParseResult.Ok(MediaMessage.ErrorMessage(reason))
    }

    private fun optStrictString(obj: JSONObject, key: String): String? {
        if (!obj.has(key) || obj.isNull(key)) return null
        val value = obj.opt(key)
        return value as? String
            ?: throw InvalidFieldTypeException("Field '$key' must be a string")
    }

    private fun optStrictBoolean(obj: JSONObject, key: String): Boolean? {
        if (!obj.has(key) || obj.isNull(key)) return null
        val value = obj.opt(key)
        return value as? Boolean
            ?: throw InvalidFieldTypeException("Field '$key' must be a boolean")
    }

    private fun optStrictLong(obj: JSONObject, key: String): Long? {
        if (!obj.has(key) || obj.isNull(key)) return null
        val value = obj.opt(key)
        return when (value) {
            is Number -> value.toLong()
            else -> throw InvalidFieldTypeException("Field '$key' must be a number")
        }
    }

    private fun optNonNegativeLong(obj: JSONObject, key: String): Long =
        (optStrictLong(obj, key) ?: 0L).coerceAtLeast(0L)

    private fun optOptionalString(obj: JSONObject, key: String, default: String): String =
        optStrictString(obj, key) ?: default

    fun serialize(message: MediaMessage): String {
        val obj = JSONObject()
        when (message) {
            is MediaMessage.PairRequest -> {
                obj.put("type", "pair")
                    .put("pin", message.pin)
                    .put("device_id", message.deviceId)
                    .put("device_name", message.deviceName)
            }
            is MediaMessage.PairedResponse -> {
                obj.put("type", "paired")
                    .put("token", message.token)
            }
            is MediaMessage.AuthRequest -> {
                obj.put("type", "auth")
                    .put("device_id", message.deviceId)
                    .put("device_name", message.deviceName)
                    .put("proto", message.proto)
                if (message.proof.isNotEmpty()) {
                    obj.put("proof", message.proof)
                } else if (message.token.isNotEmpty()) {
                    obj.put("token", message.token)
                }
                if (message.supportsRoles) {
                    obj.put("roles", true)
                }
            }
            is MediaMessage.AuthChallenge -> {
                obj.put("type", "auth_challenge")
                    .put("device_id", message.deviceId)
                    .put("client_nonce", message.clientNonce)
                    .put("proto", message.proto)
            }
            is MediaMessage.AuthChallengeResp -> {
                obj.put("type", "auth_challenge_resp")
                    .put("client_nonce", message.clientNonce)
                    .put("server_nonce", message.serverNonce)
                    .put("proto", message.proto)
            }
            is MediaMessage.AuthOk -> {
                obj.put("type", "auth_ok")
                    .put("client_nonce", message.clientNonce)
                    .put("server_nonce", message.serverNonce)
                    .put("proof", message.proof)
                    .put("proto", message.proto)
            }
            is MediaMessage.StateUpdate -> {
                val s = message.state
                obj.put("type", "state")
                    .put("status", s.status.wire)
                    .put("media_kind", s.mediaKind.wire)
                    .put("aspect", s.aspect)
                    .put("app", s.app)
                    .put("title", s.title)
                    .put("artist", s.artist)
                    .put("art_hash", s.artHash)
                if (s.artBase64 != null) {
                    obj.put("art_b64", s.artBase64)
                }
                if (s.durationMs > 0L || s.positionMs > 0L) {
                    obj.put("position_ms", s.positionMs.coerceAtLeast(0L))
                    obj.put("duration_ms", s.durationMs.coerceAtLeast(0L))
                if (message.state.sources.isNotEmpty()) obj.put("sources", JSONArray(message.state.sources))
                }
            }
            is MediaMessage.CommandMessage -> {
                obj.put("type", "cmd")
                    .put("action", message.action.action)
                if (message.seq != null) obj.put("seq", message.seq)
                if (message.mac != null) obj.put("mac", message.mac)
            }
            is MediaMessage.SeekCommandMessage -> {
                obj.put("type", "cmd")
                    .put("action", "seek")
                    .put("position_ms", message.positionMs.coerceAtLeast(0L))
                if (message.seq != null) obj.put("seq", message.seq)
                if (message.mac != null) obj.put("mac", message.mac)
            }
            is MediaMessage.SelectSourceMessage -> {
                obj.put("type", "cmd")
                    .put("action", "select_source")
                    .put("source", message.source)
                if (message.seq != null) obj.put("seq", message.seq)
                if (message.mac != null) obj.put("mac", message.mac)
            }
            is MediaMessage.HostStatsMessage -> {
                obj.put("type", "host_stats")
                    .put("cpu_percent", message.stats.cpuPercent)
                    .put("ram_used_mb", message.stats.ramUsedMb)
                    .put("ram_total_mb", message.stats.ramTotalMb)
                    .put("disk_used_percent", message.stats.diskUsedPercent)
                    .put("uptime_hours", message.stats.uptimeHours)
                    .putOpt("battery_percent", message.stats.batteryPercent)
                    .put("charging", message.stats.charging)
            }
            is MediaMessage.AgentsMessage -> {
                val arr = JSONArray()
                for (agent in message.items) {
                    arr.put(
                        JSONObject().put("app", agent.app).put("title", agent.title)
                            .put("state", agent.state.name.lowercase(java.util.Locale.ROOT))
                            .apply { if (agent.url.isNotEmpty()) put("url", agent.url) }
                            .apply { agent.removeAtMs?.let { put("left", (it - System.currentTimeMillis()) / 1000) } }
                    )
                }
                obj.put("type", "agents").put("items", arr)
            }
            is MediaMessage.PresenceMessage -> {
                obj.put("type", "presence")
                    .put("in_meeting", message.presence.inMeeting)
                    .put("mic_active", message.presence.micActive)
                    .put("app", message.presence.app)
            }
            is MediaMessage.DeckExecMessage -> {
                obj.put("type", "deck_exec")
                    .put("button_id", message.buttonId)
                if (message.seq != null) obj.put("seq", message.seq)
                if (message.mac != null) obj.put("mac", message.mac)
            }
            is MediaMessage.TeamsUnreadMessage -> {
                obj.put("type", "teams_unread").put("count", message.count).put("read", message.read)
            }
            is MediaMessage.Ignored -> Unit
            is MediaMessage.WorkNotificationsMessage -> {
                val itemsArr = JSONArray()
                for (item in message.items) {
                    val iObj = JSONObject()
                        .put("id", item.id)
                        .put("app", item.app)
                        .put("title", item.title)
                        .put("body", item.body)
                        .put("timestamp", item.timestamp)
                    if (item.focusButtonId != null) {
                        iObj.put("focus_button_id", item.focusButtonId)
                    }
                    itemsArr.put(iObj)
                }
                obj.put("type", "work_notifications")
                    .put("items", itemsArr)
            }
            is MediaMessage.Ping -> {
                obj.put("type", "ping")
            }
            is MediaMessage.Pong -> {
                obj.put("type", "pong")
            }
            is MediaMessage.ErrorMessage -> {
                obj.put("type", "error")
                    .put("reason", message.reason)
            }
        }
        return obj.toString()
    }

    fun serializeLine(message: MediaMessage): String = serialize(message) + "\n"

    fun encodePaired(token: String): String = serializeLine(MediaMessage.PairedResponse(token))

    fun encodeAuthChallengeResp(clientNonce: String, serverNonce: String): String =
        serializeLine(MediaMessage.AuthChallengeResp(clientNonce, serverNonce))

    fun encodeAuthOk(clientNonce: String, serverNonce: String, proof: String): String =
        serializeLine(MediaMessage.AuthOk(clientNonce, serverNonce, proof))

    fun encodeCommand(command: MediaCommand, seq: Long? = null, mac: String? = null): String =
        serializeLine(MediaMessage.CommandMessage(command, seq, mac))

    fun encodeSeek(positionMs: Long, seq: Long? = null, mac: String? = null): String =
        serializeLine(MediaMessage.SeekCommandMessage(positionMs.coerceAtLeast(0L), seq, mac))

    fun encodeSelectSource(source: String, seq: Long? = null, mac: String? = null): String =
        serializeLine(MediaMessage.SelectSourceMessage(source, seq, mac))

    fun encodeDeckExec(buttonId: String, seq: Long? = null, mac: String? = null): String =
        serializeLine(MediaMessage.DeckExecMessage(buttonId, seq, mac))

    fun encodeRoles(work: Boolean, homelab: Boolean): String =
        JSONObject().put("type", "roles").put("work", work).put("homelab", homelab).toString() + "\n"

    fun encodeError(reason: String): String = serializeLine(MediaMessage.ErrorMessage(reason))

    fun encodePing(): String = serializeLine(MediaMessage.Ping)

    fun encodePong(): String = serializeLine(MediaMessage.Pong)
}
