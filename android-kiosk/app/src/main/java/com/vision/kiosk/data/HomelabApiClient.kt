package com.vision.kiosk.data

import com.vision.kiosk.model.ActionResult
import com.vision.kiosk.model.HomelabState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Homelab REST istemcisi. Tüm metotlar suspend'dur ve
 * `Dispatchers.IO` üzerinde çalışır; hiçbiri yakalanmamış exception fırlatmaz,
 * her durum [ApiResult] ile döner.
 */
class HomelabApiClient(private val client: OkHttpClient = defaultClient()) {

    suspend fun fetchState(baseUrl: String, apiKey: String): ApiResult<HomelabState> =
        withContext(Dispatchers.IO) {
            val base = normalizeBaseUrl(baseUrl)
                ?: return@withContext ApiResult.Offline("Geçersiz sunucu adresi: '${baseUrl.trim()}'")
            execute("$base/api/state", apiKey, "GET", null) { body ->
                try {
                    ApiResult.Success(HomelabJsonParser.parseState(body))
                } catch (e: HomelabParseException) {
                    ApiResult.Error(-1, e.message ?: "Yanıt çözümlenemedi")
                }
            }
        }

    suspend fun executeAction(
        baseUrl: String,
        apiKey: String,
        actionId: String
    ): ApiResult<ActionResult> = withContext(Dispatchers.IO) {
        val base = normalizeBaseUrl(baseUrl)
            ?: return@withContext ApiResult.Offline("Geçersiz sunucu adresi: '${baseUrl.trim()}'")
        execute("$base/api/actions/${encodeSegment(actionId)}", apiKey, "POST", EMPTY_JSON) { body ->
            try {
                ApiResult.Success(HomelabJsonParser.parseActionResult(body))
            } catch (e: HomelabParseException) {
                ApiResult.Error(-1, e.message ?: "Yanıt çözümlenemedi")
            }
        }
    }

    /**
     * İsteği çalıştırır; ağ hatalarında Offline, HTTP hatalarında Error döner.
     * `parse` yalnızca 2xx gövdesiyle çağrılır.
     */
    private inline fun <T> execute(
        url: String,
        apiKey: String,
        method: String,
        body: okhttp3.RequestBody?,
        parse: (String) -> ApiResult<T>
    ): ApiResult<T> {
        val builder = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
        if (apiKey.isNotBlank()) builder.header(API_KEY_HEADER, apiKey)
        when (method) {
            "GET" -> builder.get()
            "DELETE" -> builder.delete()
            else -> builder.post(body ?: EMPTY_JSON_BODY)
        }
        return try {
            client.newCall(builder.build()).execute().use { response ->
                val responseBody = response.body?.string() ?: ""
                if (response.isSuccessful) {
                    parse(responseBody)
                } else {
                    val detail = responseBody.trim().ifBlank { response.message }
                    ApiResult.Error(response.code, "HTTP ${response.code}: $detail")
                }
            }
        } catch (e: IOException) {
            ApiResult.Offline("Sunucuya ulaşılamadı: ${e.message ?: e.javaClass.simpleName}")
        } catch (e: Exception) {
            ApiResult.Offline("İstek tamamlanamadı: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    companion object {
        const val API_KEY_HEADER = "X-API-Key"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val EMPTY_JSON_BODY = "{}".toRequestBody(JSON_MEDIA_TYPE)
        private val EMPTY_JSON: okhttp3.RequestBody = EMPTY_JSON_BODY

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .writeTimeout(4, TimeUnit.SECONDS)
            .callTimeout(5, TimeUnit.SECONDS)
            .build()

        /**
         * Boş veya şeması http/https olmayan adresleri reddeder; sondaki `/`
         * karakterlerini temizler. Geçersizse `null` döner (ağa çıkılmaz).
         */
        fun normalizeBaseUrl(baseUrl: String): String? {
            val trimmed = baseUrl.trim().trimEnd('/')
            if (trimmed.isEmpty()) return null
            val scheme = trimmed.substringBefore("://", "")
            if (scheme != "http" && scheme != "https") return null
            if (trimmed.substringAfter("://", "").isBlank()) return null
            return trimmed
        }

        private fun encodeSegment(segment: String): String =
            URLEncoder.encode(segment, "UTF-8").replace("+", "%20")
    }
}
