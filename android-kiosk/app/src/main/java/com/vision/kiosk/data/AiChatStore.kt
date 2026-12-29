package com.vision.kiosk.data

import com.vision.kiosk.model.ChatMessage
import org.json.JSONArray
import org.json.JSONObject

/** Sohbet geçmişi JSON okuma/yazma arayüzü (JVM birim testlerinde sahte uygulanır). */
interface AiChatStorage {
    fun readJson(): String
    fun writeJson(json: String)
}

/** Üretim deposu: `VisionPrefs.aiChatHistoryJson`. */
class PrefsAiChatStorage(private val prefs: VisionPrefs) : AiChatStorage {
    override fun readJson(): String = prefs.aiChatHistoryJson
    override fun writeJson(json: String) {
        prefs.aiChatHistoryJson = json
    }
}

/**
 * AI sohbet geçmişini yerel JSON olarak saklar; en fazla son [maxMessages] mesajı tutar.
 */
class AiChatStore(
    private val storage: AiChatStorage,
    private val maxMessages: Int = DEFAULT_MAX_MESSAGES
) {

    fun load(): List<ChatMessage> {
        val raw = storage.readJson()
        if (raw.isBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            val list = mutableListOf<ChatMessage>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id", "").trim()
                val role = o.optString("role", "").trim()
                val content = o.optString("content", "")
                if (id.isEmpty() || role.isEmpty()) continue
                list.add(
                    ChatMessage(
                        id = id,
                        role = role,
                        content = content,
                        timestampMs = o.optLong("timestampMs", 0L),
                        model = o.optString("model", "")
                    )
                )
            }
            trimToMax(list)
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun append(message: ChatMessage): List<ChatMessage> {
        val next = trimToMax(load() + message)
        write(next)
        return next
    }

    fun saveAll(messages: List<ChatMessage>): List<ChatMessage> {
        val next = trimToMax(messages)
        write(next)
        return next
    }

    fun clear() {
        storage.writeJson("[]")
    }

    private fun trimToMax(messages: List<ChatMessage>): List<ChatMessage> {
        val limit = maxMessages.coerceAtLeast(1)
        return if (messages.size > limit) messages.takeLast(limit) else messages
    }

    private fun write(messages: List<ChatMessage>) {
        val arr = JSONArray()
        for (m in messages) {
            arr.put(
                JSONObject()
                    .put("id", m.id)
                    .put("role", m.role)
                    .put("content", m.content)
                    .put("timestampMs", m.timestampMs)
                    .put("model", m.model)
            )
        }
        storage.writeJson(arr.toString())
    }

    companion object {
        const val DEFAULT_MAX_MESSAGES = 40

        fun fromPrefs(prefs: VisionPrefs): AiChatStore =
            AiChatStore(PrefsAiChatStorage(prefs))
    }
}
