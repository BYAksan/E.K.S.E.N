package com.vision.kiosk

import com.vision.kiosk.data.ApiResult
import com.vision.kiosk.data.OpenAiChatClient
import com.vision.kiosk.data.SseEvent
import com.vision.kiosk.model.AiProfile
import com.vision.kiosk.model.ChatMessage
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class OpenAiChatClientTest {

    private lateinit var server: MockWebServer
    private lateinit var client: OpenAiChatClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        client = OpenAiChatClient(OkHttpClient())
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun testProfile(apiKey: String = "", systemPrompt: String = "", suffix: String = ""): AiProfile {
        val base = server.url("/").toString().removeSuffix("/") + suffix
        return AiProfile(
            id = "test",
            name = "Test",
            baseUrl = base,
            apiKey = apiKey,
            defaultModel = "qwen2.5:7b",
            systemPrompt = systemPrompt
        )
    }

    @Test
    fun fetchModels_parsesIdsAndNormalizesV1Suffix() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"object":"list","data":[{"id":"qwen2.5:7b"},{"id":"llama3.2:3b"},{"id":"qwen2.5:7b"},{"id":" "}]}""")
        )

        val result = client.fetchModels(testProfile(apiKey = "secret-token", suffix = "/v1"))
        assertTrue("Expected Success, got $result", result is ApiResult.Success)
        val models = (result as ApiResult.Success).data
        assertEquals(listOf("qwen2.5:7b", "llama3.2:3b"), models)

        val req = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertEquals("/v1/models", req.path)
        assertEquals("Bearer secret-token", req.getHeader("Authorization"))
    }

    @Test
    fun fetchModels_omitsAuthorizationWhenApiKeyEmpty() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"data":[{"id":"m1"}]}"""))
        val result = client.testConnection(testProfile(apiKey = ""))
        assertTrue(result is ApiResult.Success)
        val req = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertNull(req.getHeader("Authorization"))
    }

    @Test
    fun fetchModels_emptyListReturnsTurkishError() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"data":[]}"""))
        val result = client.fetchModels(testProfile())
        assertTrue(result is ApiResult.Error)
        assertTrue((result as ApiResult.Error).message.contains("boş model", ignoreCase = true))
    }

    @Test
    fun fetchModels_http401ReturnsClearTurkishError() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"message":"invalid key"}}"""))
        val result = client.fetchModels(testProfile())
        assertTrue(result is ApiResult.Error)
        val err = result as ApiResult.Error
        assertEquals(401, err.code)
        assertTrue(err.message.contains("API anahtar", ignoreCase = true))
    }

    @Test
    fun fetchModels_networkFailureReturnsOffline() = runBlocking {
        server.shutdown()
        val result = client.fetchModels(testProfile())
        assertTrue(result is ApiResult.Offline)
    }

    @Test
    fun fetchModels_blankUrlReturnsOffline() = runBlocking {
        val result = client.fetchModels(AiProfile("id", "empty", "   "))
        assertTrue(result is ApiResult.Offline)
    }

    @Test
    fun streamChat_parsesSseDeltasReasoningAndDone() {
        val sseBody = buildString {
            append(": keep-alive\n\n")
            append("""data: {"choices":[{"delta":{"role":"assistant","content":""}}]}""").append("\n\n")
            append("""data: {"choices":[{"delta":{"reasoning_content":"düşünüyorum..."}}]}""").append("\n\n")
            append("""data: {"choices":[{"delta":{"content":"Merhaba "}}]}""").append("\n\n")
            append("""data: {"choices":[{"delta":{"content":"dünya!"}}]}""").append("\n\n")
            append("data: [DONE]\n\n")
        }
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "text/event-stream")
                .setBody(sseBody)
        )

        val deltas = Collections.synchronizedList(mutableListOf<String>())
        val reasoning = Collections.synchronizedList(mutableListOf<String>())
        val errorRef = AtomicReference<String?>(null)
        val doneLatch = CountDownLatch(1)

        client.streamChat(
            profile = testProfile(apiKey = "k-123", systemPrompt = "Kısa yanıt ver."),
            model = "qwen2.5:7b",
            messages = listOf(ChatMessage("1", "user", "Selam")),
            onDelta = { deltas.add(it) },
            onDone = { doneLatch.countDown() },
            onError = { errorRef.set(it); doneLatch.countDown() },
            onReasoningDelta = { reasoning.add(it) }
        )

        assertTrue("Stream timed out", doneLatch.await(5, TimeUnit.SECONDS))
        assertNull("Unexpected error: ${errorRef.get()}", errorRef.get())
        assertEquals("Merhaba dünya!", deltas.joinToString(""))
        assertEquals("düşünüyorum...", reasoning.joinToString(""))

        val req = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertEquals("/v1/chat/completions", req.path)
        assertEquals("Bearer k-123", req.getHeader("Authorization"))
        val sent = req.body.readUtf8()
        assertTrue(sent.contains("\"stream\":true"))
        assertTrue(sent.contains("\"role\":\"system\""))
        assertTrue(sent.contains("Kısa yanıt ver."))
    }

    @Test
    fun streamChat_eofWithoutDoneStillCompletes() {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""data: {"choices":[{"delta":{"content":"Tamam"}}]}""" + "\n")
        )
        val text = StringBuilder()
        val doneLatch = CountDownLatch(1)
        val errorRef = AtomicReference<String?>(null)

        client.streamChat(
            profile = testProfile(),
            model = "m1",
            messages = listOf(ChatMessage("1", "user", "Test")),
            onDelta = { synchronized(text) { text.append(it) } },
            onDone = { doneLatch.countDown() },
            onError = { errorRef.set(it); doneLatch.countDown() }
        )

        assertTrue(doneLatch.await(5, TimeUnit.SECONDS))
        assertNull(errorRef.get())
        assertEquals("Tamam", text.toString())
    }

    @Test
    fun streamChat_httpErrorInvokesOnError() {
        server.enqueue(
            MockResponse()
                .setResponseCode(404)
                .setBody("""{"error":{"message":"model not found"}}""")
        )
        val errLatch = CountDownLatch(1)
        val errorRef = AtomicReference<String?>(null)

        client.streamChat(
            profile = testProfile(),
            model = "missing",
            messages = listOf(ChatMessage("1", "user", "Test")),
            onDelta = {},
            onDone = { errLatch.countDown() },
            onError = { errorRef.set(it); errLatch.countDown() }
        )

        assertTrue(errLatch.await(5, TimeUnit.SECONDS))
        val msg = errorRef.get()!!
        assertTrue(msg.contains("404"))
        assertTrue(msg.contains("model not found"))
    }

    @Test
    fun streamChat_cancelStopsQuietlyWithoutError() {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""data: {"choices":[{"delta":{"content":"part1"}}]}""" + "\n\n")
                .throttleBody(4, 250, TimeUnit.MILLISECONDS)
        )
        val errorCalled = AtomicBoolean(false)
        val call = client.streamChat(
            profile = testProfile(),
            model = "m1",
            messages = listOf(ChatMessage("1", "user", "Uzun")),
            onDelta = {},
            onDone = {},
            onError = { errorCalled.set(true) }
        )
        call.cancel()
        Thread.sleep(200)
        assertTrue(call.isCanceled())
        assertTrue(!errorCalled.get())
    }

    @Test
    fun parseSseLine_edgeCases() {
        assertEquals(SseEvent.Ignored, OpenAiChatClient.parseSseLine(""))
        assertEquals(SseEvent.Ignored, OpenAiChatClient.parseSseLine(": comment"))
        assertEquals(SseEvent.Ignored, OpenAiChatClient.parseSseLine("event: ping"))
        assertEquals(SseEvent.Done, OpenAiChatClient.parseSseLine("data: [DONE]"))
        assertEquals(
            SseEvent.ContentDelta("selam"),
            OpenAiChatClient.parseSseLine("""data: {"choices":[{"delta":{"content":"selam"}}]}""")
        )
        assertEquals(
            SseEvent.ReasoningDelta("hmm"),
            OpenAiChatClient.parseSseLine("""data: {"choices":[{"delta":{"reasoning_content":"hmm"}}]}""")
        )
        assertEquals(
            SseEvent.Error("rate limit"),
            OpenAiChatClient.parseSseLine("""data: {"error":{"message":"rate limit"}}""")
        )
        assertEquals(SseEvent.Ignored, OpenAiChatClient.parseSseLine("data: {broken json"))
    }
}
