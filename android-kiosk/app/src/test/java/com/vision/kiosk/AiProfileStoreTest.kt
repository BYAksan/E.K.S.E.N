package com.vision.kiosk

import com.vision.kiosk.data.AiChatStorage
import com.vision.kiosk.data.AiChatStore
import com.vision.kiosk.data.AiProfileStorage
import com.vision.kiosk.data.AiProfileStore
import com.vision.kiosk.model.AiProfile
import com.vision.kiosk.model.ChatMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AiProfileStoreTest {

    private class FakeProfileStorage : AiProfileStorage {
        var json = "[]"
        var activeId = ""
        override fun readProfilesJson(): String = json
        override fun writeProfilesJson(json: String) {
            this.json = json
        }

        override fun readActiveProfileId(): String = activeId
        override fun writeActiveProfileId(id: String) {
            this.activeId = id
        }
    }

    private class FakeChatStorage : AiChatStorage {
        var json = "[]"
        override fun readJson(): String = json
        override fun writeJson(json: String) {
            this.json = json
        }
    }

    @Test
    fun emptyStorage_returnsDefaultHomelabProfileWithNoSecret() {
        val store = AiProfileStore(FakeProfileStorage())
        val profiles = store.listProfiles()
        assertEquals(1, profiles.size)
        val active = store.getActiveProfile()
        assertEquals("homelab-default", active.id)
        assertEquals("homelab (llama-swap)", active.name)
        assertEquals(AiProfileStore.DEFAULT_PROFILE_BASE_URL, active.baseUrl)
        assertEquals("", active.apiKey)
    }

    @Test
    fun corruptStorage_recoversWithDefaultProfile() {
        val storage = FakeProfileStorage().apply { json = "{corrupt" }
        val store = AiProfileStore(storage)
        assertEquals(1, store.listProfiles().size)
        assertEquals("homelab-default", store.getActiveProfile().id)
    }

    @Test
    fun crud_saveSelectUpdateAndDelete() {
        val store = AiProfileStore(FakeProfileStorage())
        val second = store.saveProfile(
            AiProfile(
                id = "laptop",
                name = "Backup Laptop",
                baseUrl = "http://192.168.1.120:11434/",
                apiKey = "tok",
                defaultModel = "llama3.2",
                systemPrompt = "Türkçe konuş."
            )
        )
        assertEquals("http://192.168.1.120:11434", second.baseUrl)
        assertEquals(2, store.listProfiles().size)

        assertTrue(store.setActiveProfile("laptop"))
        assertFalse(store.setActiveProfile("nonexistent"))
        assertEquals("laptop", store.getActiveProfile().id)

        // Upsert updates existing profile
        store.saveProfile(second.copy(defaultModel = "qwen2.5:14b"))
        assertEquals(2, store.listProfiles().size)
        assertEquals("qwen2.5:14b", store.getActiveProfile().defaultModel)

        // Deleting active falls back to remaining profile
        val afterDelete = store.deleteProfile("laptop")
        assertEquals(1, afterDelete.size)
        assertEquals("homelab-default", store.getActiveProfile().id)

        // Deleting last profile preserves default
        val afterDeleteLast = store.deleteProfile("homelab-default")
        assertEquals(1, afterDeleteLast.size)
        assertEquals("homelab-default", afterDeleteLast.first().id)
    }

    @Test
    fun chatStore_capsHistoryAt40AndClears() {
        val store = AiChatStore(FakeChatStorage())
        for (i in 1..45) {
            store.append(ChatMessage(id = "m-$i", role = if (i % 2 == 0) "assistant" else "user", content = "msg $i"))
        }
        val loaded = store.load()
        assertEquals(40, loaded.size)
        assertEquals("m-6", loaded.first().id)
        assertEquals("m-45", loaded.last().id)

        store.clear()
        assertTrue(store.load().isEmpty())
    }
}
