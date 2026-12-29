package com.vision.kiosk.data

import com.vision.kiosk.model.AppShortcut
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI

/**
 * `low-level-homelab` sunucusunda yalnızca o an TCP bağlantısı kabul eden
 * (canlı ve erişilebilir) web servislerini paralel olarak keşfeder.
 */
class HomelabAppDiscoverer(
    private val probePort: (host: String, port: Int, timeoutMs: Int) -> Boolean = ::tcpProbe
) {

    suspend fun discoverReachable(
        rawHost: String,
        timeoutMs: Int = DEFAULT_TIMEOUT_MS
    ): List<AppShortcut> = withContext(Dispatchers.IO) {
        if (rawHost.isBlank()) return@withContext emptyList()
        val candidates = AppShortcutsRegistry.lowLevelProbeCandidates(rawHost)
        if (candidates.isEmpty()) return@withContext emptyList()

        coroutineScope {
            candidates.map { candidate ->
                async {
                    val target = extractHostPort(candidate.url) ?: return@async null
                    val reachable = try {
                        probePort(target.first, target.second, timeoutMs)
                    } catch (_: Throwable) {
                        false
                    }
                    if (reachable) candidate else null
                }
            }.awaitAll().filterNotNull()
        }
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS = 700

        fun extractHostPort(url: String): Pair<String, Int>? {
            return try {
                val uri = URI(url)
                val host = uri.host ?: return null
                val port = when {
                    uri.port > 0 -> uri.port
                    uri.scheme.equals("https", ignoreCase = true) -> 443
                    uri.scheme.equals("http", ignoreCase = true) -> 80
                    else -> return null
                }
                host to port
            } catch (_: Throwable) {
                null
            }
        }

        fun tcpProbe(host: String, port: Int, timeoutMs: Int): Boolean {
            return try {
                Socket().use { socket ->
                    socket.connect(InetSocketAddress(host, port), timeoutMs)
                }
                true
            } catch (_: Throwable) {
                false
            }
        }
    }
}
