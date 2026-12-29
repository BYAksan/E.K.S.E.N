package com.vision.kiosk.data

import com.vision.kiosk.BuildConfig
import com.vision.kiosk.model.AiProfile
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** AI profil JSON okuma/yazma arayüzü (JVM birim testlerinde sahte uygulanır). */
interface AiProfileStorage {
    fun readProfilesJson(): String
    fun writeProfilesJson(json: String)
    fun readActiveProfileId(): String
    fun writeActiveProfileId(id: String)
}

/** Üretim deposu: `VisionPrefs.aiProfilesJson` ve `VisionPrefs.activeAiProfileId`. */
class PrefsAiProfileStorage(private val prefs: VisionPrefs) : AiProfileStorage {
    override fun readProfilesJson(): String = prefs.aiProfilesJson
    override fun writeProfilesJson(json: String) {
        prefs.aiProfilesJson = json
    }

    override fun readActiveProfileId(): String = prefs.activeAiProfileId
    override fun writeActiveProfileId(id: String) {
        prefs.activeAiProfileId = id
    }
}

/**
 * Çoklu OpenAI-uyumlu AI profil deposu.
 * Liste boş veya bozuksa varsayılan `homelab (llama-swap)` profilini sağlar.
 */
class AiProfileStore(private val storage: AiProfileStorage) {

    fun listProfiles(): List<AiProfile> {
        val parsed = readRaw()
        return if (parsed.isEmpty()) listOf(defaultProfile()) else parsed
    }

    fun getActiveProfile(): AiProfile {
        val profiles = listProfiles()
        val activeId = storage.readActiveProfileId()
        return profiles.firstOrNull { it.id == activeId } ?: profiles.first()
    }

    fun setActiveProfile(id: String): Boolean {
        val profiles = listProfiles()
        if (profiles.none { it.id == id }) return false
        storage.writeActiveProfileId(id)
        return true
    }

    /** Profili ID'ye göre ekler veya günceller; ID boşsa UUID üretir. */
    fun saveProfile(profile: AiProfile): AiProfile {
        val cleanId = profile.id.trim().ifBlank { "ai-${UUID.randomUUID()}" }
        val clean = AiProfile(
            id = cleanId,
            name = profile.name.trim().ifBlank { DEFAULT_PROFILE_NAME },
            baseUrl = profile.baseUrl.trim().trimEnd('/'),
            apiKey = profile.apiKey.trim(),
            defaultModel = profile.defaultModel.trim(),
            systemPrompt = profile.systemPrompt.trim()
        )
        val current = listProfiles().toMutableList()
        val existingIdx = current.indexOfFirst { it.id == clean.id }
        if (existingIdx >= 0) {
            current[existingIdx] = clean
        } else {
            current.add(clean)
        }
        writeRaw(current)
        if (storage.readActiveProfileId().isBlank() || current.size == 1) {
            storage.writeActiveProfileId(clean.id)
        }
        return clean
    }

    /**
     * Profili siler. En az bir profil (varsayılan) her zaman korunur.
     * Aktif profil silinirse kalan ilk profil aktif yapılır.
     */
    fun deleteProfile(id: String): List<AiProfile> {
        val remaining = listProfiles().filterNot { it.id == id }
        val nextList = if (remaining.isEmpty()) listOf(defaultProfile()) else remaining
        writeRaw(nextList)
        val activeId = storage.readActiveProfileId()
        if (activeId == id || nextList.none { it.id == activeId }) {
            storage.writeActiveProfileId(nextList.first().id)
        }
        return nextList
    }

    private fun readRaw(): List<AiProfile> {
        val json = storage.readProfilesJson()
        if (json.isBlank()) return emptyList()
        return try {
            val arr = JSONArray(json)
            val result = mutableListOf<AiProfile>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id", "").trim()
                val baseUrl = o.optString("baseUrl", "").trim()
                if (id.isEmpty() || baseUrl.isEmpty()) continue
                result.add(
                    AiProfile(
                        id = id,
                        name = o.optString("name", id).trim().ifBlank { id },
                        baseUrl = baseUrl.trimEnd('/'),
                        apiKey = o.optString("apiKey", ""),
                        defaultModel = o.optString("defaultModel", ""),
                        systemPrompt = o.optString("systemPrompt", "")
                    )
                )
            }
            result
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun writeRaw(profiles: List<AiProfile>) {
        val arr = JSONArray()
        for (p in profiles) {
            arr.put(
                JSONObject()
                    .put("id", p.id)
                    .put("name", p.name)
                    .put("baseUrl", p.baseUrl)
                    .put("apiKey", p.apiKey)
                    .put("defaultModel", p.defaultModel)
                    .put("systemPrompt", p.systemPrompt)
            )
        }
        storage.writeProfilesJson(arr.toString())
    }

    companion object {
        const val DEFAULT_PROFILE_ID = "homelab-default"
        const val DEFAULT_PROFILE_NAME = "homelab (llama-swap)"
        const val DEFAULT_PROFILE_BASE_URL = BuildConfig.DEFAULT_AI_BASE_URL

        fun defaultProfile(): AiProfile = AiProfile(
            id = DEFAULT_PROFILE_ID,
            name = DEFAULT_PROFILE_NAME,
            baseUrl = DEFAULT_PROFILE_BASE_URL,
            apiKey = "",
            defaultModel = "",
            systemPrompt = ""
        )

        fun fromPrefs(prefs: VisionPrefs): AiProfileStore =
            AiProfileStore(PrefsAiProfileStorage(prefs))
    }
}
