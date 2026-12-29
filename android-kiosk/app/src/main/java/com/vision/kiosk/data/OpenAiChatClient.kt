package com.vision.kiosk.data

import com.vision.kiosk.model.AiProfile
import com.vision.kiosk.model.ChatMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Ayrıştırılmış SSE olayı (birim testleri için açık). */
sealed class SseEvent {
    object Done : SseEvent()
    object Ignored : SseEvent()
    data class ContentDelta(val text: String) : SseEvent()
    data class ReasoningDelta(val text: String) : SseEvent()
    data class Error(val message: String) : SseEvent()
}

/**
 * OpenAI-uyumlu `/v1/models` ve streaming `/v1/chat/completions` istemcisi.
 * Saf Kotlin + OkHttp; MockWebServer ile JVM üzerinde doğrudan test edilir.
 */
class OpenAiChatClient(
    private val httpClient: OkHttpClient = defaultClient()
) {

    private val streamingClient: OkHttpClient by lazy {
        httpClient.newBuilder()
            .readTimeout(STREAM_READ_TIMEOUT_SEC, TimeUnit.SECONDS)
            .build()
    }

    /** `GET <baseUrl>/v1/models` çağrısıyla kullanılabilir model ID listesini çeker. */
    suspend fun fetchModels(profile: AiProfile): ApiResult<List<String>> = withContext(Dispatchers.IO) {
        val normalized = normalizeBaseUrl(profile.baseUrl)
        if (normalized.isBlank()) {
            return@withContext ApiResult.Offline("AI sunucu adresi boş. Ayarlar'dan tanımlayın.")
        }

        val requestBuilder = Request.Builder()
            .url("$normalized/v1/models")
            .header("Accept", "application/json")
            .get()
        if (profile.apiKey.isNotBlank()) {
            requestBuilder.header("Authorization", "Bearer ${profile.apiKey.trim()}")
        }

        val request = try {
            requestBuilder.build()
        } catch (e: IllegalArgumentException) {
            return@withContext ApiResult.Offline("Geçersiz sunucu adresi: ${profile.baseUrl}")
        }

        try {
            httpClient.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    return@withContext ApiResult.Error(
                        code = response.code,
                        message = formatHttpError(response.code, body, response.message)
                    )
                }

                try {
                    val models = parseModelsResponse(body)
                    if (models.isEmpty()) {
                        ApiResult.Error(response.code, "Sunucudan boş model listesi döndü.")
                    } else {
                        ApiResult.Success(models)
                    }
                } catch (e: Exception) {
                    ApiResult.Error(response.code, "Model listesi çözümlenemedi: ${e.message ?: "geçersiz JSON"}")
                }
            }
        } catch (e: IOException) {
            ApiResult.Offline("Sunucuya ulaşılamadı: ${e.message ?: e.javaClass.simpleName}")
        } catch (e: Exception) {
            ApiResult.Offline("Bağlantı hatası: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    /** Ayarlar ekranındaki bağlantı testi; doğrudan `fetchModels` sonucunu döner. */
    suspend fun testConnection(profile: AiProfile): ApiResult<List<String>> = fetchModels(profile)

    /**
     * `POST <baseUrl>/v1/chat/completions` (`"stream": true`) başlatır.
     * Döndürülen [Call] üzerinden `cancel()` çağrıldığında akış sessizce sonlandırılır.
     * Not: Callback'ler OkHttp arka plan thread'inde çalışır; UI katmanı Main thread'e post etmelidir.
     */
    fun streamChat(
        profile: AiProfile,
        model: String,
        messages: List<ChatMessage>,
        onDelta: (String) -> Unit,
        onDone: () -> Unit,
        onError: (String) -> Unit,
        onReasoningDelta: ((String) -> Unit)? = null
    ): Call {
        val normalized = normalizeBaseUrl(profile.baseUrl)
        if (normalized.isBlank()) {
            onError("AI sunucu adresi boş. Ayarlar'dan tanımlayın.")
            return cancelledNoOpCall()
        }
        val cleanModel = model.trim().ifBlank { profile.defaultModel.trim() }
        if (cleanModel.isBlank()) {
            onError("Kullanılacak model seçilmedi. Önce model listesini yenileyin.")
            return cancelledNoOpCall()
        }

        val payload = buildChatRequestBody(profile, cleanModel, messages)
        val requestBuilder = Request.Builder()
            .url("$normalized/v1/chat/completions")
            .header("Accept", "text/event-stream")
            .header("Content-Type", "application/json")
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
        if (profile.apiKey.isNotBlank()) {
            requestBuilder.header("Authorization", "Bearer ${profile.apiKey.trim()}")
        }

        val request = try {
            requestBuilder.build()
        } catch (e: IllegalArgumentException) {
            onError("Geçersiz sunucu adresi: ${profile.baseUrl}")
            return cancelledNoOpCall()
        }

        val finished = AtomicBoolean(false)
        val call = streamingClient.newCall(request)

        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (call.isCanceled()) {
                    finished.set(true)
                    return
                }
                if (finished.compareAndSet(false, true)) {
                    onError("Ağ hatası: ${e.message ?: e.javaClass.simpleName}")
                }
            }

            override fun onResponse(call: Call, response: Response) {
                response.use { res ->
                    if (call.isCanceled()) {
                        finished.set(true)
                        return
                    }
                    if (!res.isSuccessful) {
                        val errBody = try {
                            res.body?.string().orEmpty()
                        } catch (_: Exception) {
                            ""
                        }
                        if (finished.compareAndSet(false, true)) {
                            onError(formatHttpError(res.code, errBody, res.message))
                        }
                        return
                    }

                    val body = res.body
                    if (body == null) {
                        if (finished.compareAndSet(false, true)) {
                            onError("Sunucudan boş yanıt gövdesi geldi.")
                        }
                        return
                    }

                    try {
                        val source = body.source()
                        while (!source.exhausted()) {
                            if (call.isCanceled()) {
                                finished.set(true)
                                return
                            }
                            val line = source.readUtf8Line() ?: break
                            when (val event = parseSseLine(line)) {
                                SseEvent.Ignored -> Unit
                                SseEvent.Done -> {
                                    if (finished.compareAndSet(false, true)) {
                                        onDone()
                                    }
                                    return
                                }
                                is SseEvent.ContentDelta -> {
                                    if (!call.isCanceled()) {
                                        onDelta(event.text)
                                    }
                                }
                                is SseEvent.ReasoningDelta -> {
                                    if (!call.isCanceled()) {
                                        onReasoningDelta?.invoke(event.text)
                                    }
                                }
                                is SseEvent.Error -> {
                                    if (finished.compareAndSet(false, true)) {
                                        onError(event.message)
                                    }
                                    return
                                }
                            }
                        }
                        // Bazı OpenAI-uyumlu sunucular EOF'ta [DONE] göndermeden kapatır.
                        if (!call.isCanceled() && finished.compareAndSet(false, true)) {
                            onDone()
                        }
                    } catch (e: IOException) {
                        if (call.isCanceled()) {
                            finished.set(true)
                            return
                        }
                        if (finished.compareAndSet(false, true)) {
                            onError("Akış kesildi: ${e.message ?: e.javaClass.simpleName}")
                        }
                    } catch (e: Exception) {
                        if (call.isCanceled()) {
                            finished.set(true)
                            return
                        }
                        if (finished.compareAndSet(false, true)) {
                            onError("Yanıt işlenemedi: ${e.message ?: e.javaClass.simpleName}")
                        }
                    }
                }
            }
        })

        return call
    }

    private fun cancelledNoOpCall(): Call {
        val dummy = Request.Builder().url("http://localhost/").build()
        return httpClient.newCall(dummy).also { it.cancel() }
    }

    private fun buildChatRequestBody(
        profile: AiProfile,
        model: String,
        messages: List<ChatMessage>
    ): JSONObject {
        val msgArray = JSONArray()
        if (profile.systemPrompt.isNotBlank()) {
            msgArray.put(
                JSONObject()
                    .put("role", "system")
                    .put("content", profile.systemPrompt.trim())
            )
        }
        for (msg in messages) {
            val content = msg.content
            if (content.isBlank()) continue
            val role = when (msg.role.lowercase()) {
                "system", "user", "assistant" -> msg.role.lowercase()
                else -> "user"
            }
            msgArray.put(
                JSONObject()
                    .put("role", role)
                    .put("content", content)
            )
        }
        return JSONObject()
            .put("model", model)
            .put("stream", true)
            .put("messages", msgArray)
    }

    private fun formatHttpError(code: Int, rawBody: String, statusMessage: String): String {
        val extracted = extractApiErrorMessage(rawBody)
        return when (code) {
            401 -> "HTTP 401 — API anahtarını kontrol edin."
            403 -> "HTTP 403 — Bu işlem için yetki reddedildi."
            404 -> extracted?.let { "HTTP 404 — Uç nokta veya model bulunamadı: $it" }
                ?: "HTTP 404 — Uç nokta veya model bulunamadı."
            else -> {
                val detail = extracted ?: statusMessage.ifBlank { "Sunucu hatası" }
                "HTTP $code: $detail"
            }
        }
    }

    private fun extractApiErrorMessage(rawBody: String): String? {
        val trimmed = rawBody.trim()
        if (trimmed.isEmpty()) return null
        return try {
            val root = JSONObject(trimmed)
            val errObj = root.optJSONObject("error")
            val msg = errObj?.optString("message", "").orEmpty().ifBlank {
                root.optString("error", "").ifBlank {
                    root.optString("message", "")
                }
            }
            msg.ifBlank { null }
        } catch (_: Exception) {
            trimmed.take(200).ifBlank { null }
        }
    }

    companion object {
        const val STREAM_READ_TIMEOUT_SEC = 60L
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()

        /** Sondaki `/` ve varsa `/v1` ekini temizler; çift `/v1/v1` hatasını önler. */
        fun normalizeBaseUrl(baseUrl: String): String {
            var cleaned = baseUrl.trim().trimEnd('/')
            if (cleaned.endsWith("/v1", ignoreCase = true)) {
                cleaned = cleaned.dropLast(3).trimEnd('/')
            }
            return cleaned
        }

        internal fun parseModelsResponse(json: String): List<String> {
            val root = JSONObject(json)
            val data = root.optJSONArray("data") ?: return emptyList()
            val out = mutableListOf<String>()
            val seen = mutableSetOf<String>()
            for (i in 0 until data.length()) {
                val item = data.optJSONObject(i) ?: continue
                val id = item.optString("id", "").trim()
                if (id.isNotEmpty() && seen.add(id)) {
                    out.add(id)
                }
            }
            return out
        }

        /** Tek bir SSE satırını OpenAI akış olayına dönüştürür. */
        internal fun parseSseLine(line: String): SseEvent {
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith(":")) return SseEvent.Ignored
            if (!trimmed.startsWith("data:")) return SseEvent.Ignored

            val payload = trimmed.removePrefix("data:").trimStart()
            if (payload.isEmpty()) return SseEvent.Ignored
            if (payload == "[DONE]") return SseEvent.Done

            return try {
                val root = JSONObject(payload)
                val errObj = root.optJSONObject("error")
                if (errObj != null) {
                    val msg = errObj.optString("message", "Sunucu akış hatası")
                    return SseEvent.Error(msg.ifBlank { "Sunucu akış hatası" })
                }
                val choices = root.optJSONArray("choices") ?: return SseEvent.Ignored
                if (choices.length() == 0) return SseEvent.Ignored
                val choice = choices.optJSONObject(0) ?: return SseEvent.Ignored
                val delta = choice.optJSONObject("delta") ?: return SseEvent.Ignored

                val content = if (!delta.isNull("content")) delta.optString("content", "") else ""
                if (content.isNotEmpty()) {
                    return SseEvent.ContentDelta(content)
                }
                val reasoning = if (!delta.isNull("reasoning_content")) {
                    delta.optString("reasoning_content", "")
                } else {
                    ""
                }
                if (reasoning.isNotEmpty()) {
                    return SseEvent.ReasoningDelta(reasoning)
                }
                SseEvent.Ignored
            } catch (_: Exception) {
                SseEvent.Ignored
            }
        }
    }
}
