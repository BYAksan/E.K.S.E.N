package com.vision.kiosk.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.util.concurrent.TimeUnit

enum class LanKind { HOMELAB, AI, HERMES }

data class LanService(
    val kind: LanKind,
    val name: String,
    val host: String,
    val port: Int,
    val models: List<String> = emptyList(),
    val needsKey: Boolean = false
) {
    val url: String get() = "http://$host:$port"
    val address: String get() = "$host : $port"
}

/**
 * Yalnız kullanıcı Ayarlar'da ilgili bölümü açınca çalışan tek seferlik /24 taraması.
 * Bilinen portlara TCP bağlantısı dener, açık olanları HTTP yanıtından tanır.
 */
class LanScanner {

    private val http = OkHttpClient.Builder()
        .connectTimeout(1, TimeUnit.SECONDS)
        .readTimeout(3, TimeUnit.SECONDS)
        .followRedirects(false)
        .build()

    suspend fun scan(): List<LanService> = withContext(Dispatchers.IO) {
        val own = ownAddress() ?: return@withContext emptyList()
        val prefix = own.substringBeforeLast('.')
        val gate = Semaphore(PARALLEL)
        coroutineScope {
            (1..254).map { "$prefix.$it" }.filter { it != own }.flatMap { host ->
                PORTS.map { port ->
                    async {
                        gate.withPermit { if (isOpen(host, port)) identify(host, port) else null }
                    }
                }
            }.awaitAll().filterNotNull()
                .sortedWith(compareBy({ it.host.substringAfterLast('.').toInt() }, { it.port }))
        }
    }

    private fun ownAddress(): String? = try {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback && (it.name.startsWith("wlan") || it.name.startsWith("eth")) }
            .flatMap { it.inetAddresses.toList() }
            .firstOrNull { it is Inet4Address && it.isSiteLocalAddress }
            ?.hostAddress
    } catch (_: Exception) {
        null
    }

    private fun isOpen(host: String, port: Int): Boolean = try {
        Socket().use { it.connect(InetSocketAddress(host, port), CONNECT_MS) }
        true
    } catch (_: Exception) {
        false
    }

    private fun identify(host: String, port: Int): LanService? {
        if (port == PORT_HERMES) return LanService(LanKind.HERMES, "Hermes", host, port)
        val models = get("http://$host:$port/v1/models")
        if (models != null) {
            val (code, body) = models
            if (code == 200) {
                val ids = modelIds(body)
                if (ids.isNotEmpty()) return LanService(LanKind.AI, aiName(port, body), host, port, ids)
            }
        }
        val state = get("http://$host:$port/api/state") ?: return null
        val (code, body) = state
        return when {
            code == 200 && isHomelabState(body) -> LanService(LanKind.HOMELAB, "Homelab paneli", host, port)
            code == 401 && models?.first == 404 ->
                LanService(LanKind.HOMELAB, "Homelab paneli", host, port, needsKey = true)
            models?.first == 401 ->
                LanService(LanKind.AI, aiName(port, ""), host, port, needsKey = true)
            else -> null
        }
    }

    private fun get(url: String): Pair<Int, String>? = try {
        http.newCall(Request.Builder().url(url).build()).execute().use {
            it.code to it.peekBody(MAX_BODY).string()
        }
    } catch (_: Exception) {
        null
    }

    companion object {
        private const val PORT_HERMES = 9119
        private val PORTS = listOf(8080, 11434, 1234, PORT_HERMES)
        private const val PARALLEL = 64
        private const val CONNECT_MS = 400
        private const val MAX_BODY = 256L * 1024L

        internal fun modelIds(body: String): List<String> = try {
            OpenAiChatClient.parseModelsResponse(body)
        } catch (_: Exception) {
            emptyList()
        }

        internal fun aiName(port: Int, body: String): String = when {
            port == 11434 -> "Ollama"
            port == 1234 -> "LM Studio"
            body.contains("llama-swap") -> "llama-swap"
            else -> "AI sunucusu"
        }

        internal fun isHomelabState(body: String): Boolean = try {
            JSONObject(body).has("services")
        } catch (_: Exception) {
            false
        }
    }
}
