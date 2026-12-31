package com.vision.kiosk.media

import com.vision.kiosk.model.PairResult
import java.net.URI
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale
import java.util.UUID

/**
 * Tabletin medya adresini tarayıcıda açan PC için PIN sayfası.
 * Doğru PIN, o PC'ye özel kurulum dosyasını (ajan + eşleşme anahtarı) indirir.
 *
 * Saf Kotlin sınıfıdır (`android.*` bağımlılığı yoktur).
 */
class MediaWebSetup(
    private val agentZip: () -> ByteArray?,
    private val pair: (pin: String, deviceId: String, remoteIp: String) -> PairResult,
    private val newDeviceId: () -> String = { "web-" + UUID.randomUUID() },
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val random: SecureRandom = SecureRandom()
) {
    data class Response(val status: String, val html: String)

    private data class HostPort(val host: String, val port: Int?)

    private val csrfLock = Any()
    private val csrfTokens = LinkedHashMap<String, Long>()

    fun clearCsrfTokens() {
        synchronized(csrfLock) {
            csrfTokens.clear()
        }
    }

    /** [tabletHost] ve [port] soketten gelir; istek başlıklarından alınmaz. */
    fun handle(
        method: String,
        path: String,
        body: String,
        remoteIp: String,
        tabletHost: String,
        port: Int,
        headers: Map<String, String> = emptyMap()
    ): Response {
        if (method == "GET" && path == "/") {
            return Response("200 OK", form(error = null, csrfToken = issueCsrfToken()))
        }
        if (method != "POST" || path != "/bagla") {
            return Response("404 Not Found", form(error = null, csrfToken = null))
        }

        val normalizedHeaders = HashMap<String, String>(headers.size)
        for ((k, v) in headers) {
            normalizedHeaders[k.trim().lowercase(Locale.US)] = v.trim()
        }

        val params = parseFormBody(body)
        if (!isSameOriginRequest(normalizedHeaders, tabletHost, port) || !consumeCsrfToken(params["csrf"].orEmpty())) {
            return Response(
                "403 Forbidden",
                form(error = "Güvenlik doğrulaması başarısız. Sayfayı yenileyip tekrar deneyin.", csrfToken = null)
            )
        }

        val zip = agentZip() ?: return Response(
            "500 Internal Server Error",
            form(error = "Kurulum dosyası bulunamadı.", csrfToken = issueCsrfToken())
        )
        val pin = params["pin"].orEmpty().filter { it.isDigit() }
        val deviceId = newDeviceId()
        return when (val result = pair(pin, deviceId, remoteIp)) {
            is PairResult.Success -> Response("200 OK", done(installScript(zip, deviceId, result.token, tabletHost, port)))
            is PairResult.Error -> Response(
                "403 Forbidden",
                form(error = "PIN yanlış ya da süresi dolmuş. Tabletteki güncel PIN'i yazın.", csrfToken = issueCsrfToken())
            )
        }
    }

    private fun issueCsrfToken(): String = synchronized(csrfLock) {
        val now = nowMs()
        pruneExpiredCsrfLocked(now)
        while (csrfTokens.size >= MAX_CSRF_TOKENS) {
            val oldestKey = csrfTokens.keys.firstOrNull() ?: break
            csrfTokens.remove(oldestKey)
        }
        val bytes = ByteArray(CSRF_TOKEN_BYTES)
        random.nextBytes(bytes)
        val token = toHex(bytes)
        csrfTokens[token] = now + CSRF_TTL_MS
        token
    }

    private fun consumeCsrfToken(candidate: String): Boolean = synchronized(csrfLock) {
        val now = nowMs()
        pruneExpiredCsrfLocked(now)
        if (candidate.isEmpty()) return@synchronized false
        val candidateBytes = candidate.toByteArray(Charsets.UTF_8)
        var matchedKey: String? = null
        for (stored in csrfTokens.keys) {
            if (MessageDigest.isEqual(candidateBytes, stored.toByteArray(Charsets.UTF_8))) {
                matchedKey = stored
            }
        }
        if (matchedKey != null) {
            csrfTokens.remove(matchedKey)
            true
        } else {
            false
        }
    }

    private fun pruneExpiredCsrfLocked(now: Long) {
        val it = csrfTokens.entries.iterator()
        while (it.hasNext()) {
            if (now >= it.next().value) {
                it.remove()
            }
        }
    }

    private fun isSameOriginRequest(headers: Map<String, String>, tabletHost: String, port: Int): Boolean {
        val secFetchSite = headers["sec-fetch-site"]?.lowercase(Locale.US)
        if (!secFetchSite.isNullOrEmpty() && secFetchSite != "same-origin" && secFetchSite != "none") {
            return false
        }

        val hostHeader = headers["host"]
        val expectedTarget = if (!hostHeader.isNullOrEmpty()) {
            parseHostHeader(hostHeader) ?: return false
        } else {
            HostPort(normalizeHost(tabletHost), port)
        }

        val origin = headers["origin"]
        if (!origin.isNullOrEmpty() && !matchesOriginUri(origin, expectedTarget)) {
            return false
        }

        val referer = headers["referer"]
        if (!referer.isNullOrEmpty() && !matchesOriginUri(referer, expectedTarget)) {
            return false
        }

        return true
    }

    private fun matchesOriginUri(rawUri: String, expected: HostPort): Boolean {
        if (rawUri.equals("null", ignoreCase = true)) return false
        val uri = runCatching { URI(rawUri) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase(Locale.US) ?: return false
        if (scheme != "http" && scheme != "https") return false
        val rawHost = uri.host ?: return false
        val host = normalizeHost(rawHost)
        if (host != expected.host) return false

        val defaultPort = if (scheme == "https") 443 else 80
        val uriPort = if (uri.port != -1) uri.port else defaultPort
        return if (expected.port != null) {
            uriPort == expected.port
        } else {
            uriPort == defaultPort
        }
    }

    private fun parseHostHeader(raw: String): HostPort? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() || it == '/' || it == '@' }) return null
        if (trimmed.startsWith("[")) {
            val closeBracket = trimmed.indexOf(']')
            if (closeBracket <= 1) return null
            val host = normalizeHost(trimmed.substring(1, closeBracket))
            val rest = trimmed.substring(closeBracket + 1)
            return when {
                rest.isEmpty() -> HostPort(host, null)
                rest.startsWith(":") -> {
                    val p = rest.substring(1).toIntOrNull() ?: return null
                    if (p !in 1..65535) return null
                    HostPort(host, p)
                }
                else -> null
            }
        }
        val colon = trimmed.indexOf(':')
        if (colon < 0) {
            return HostPort(normalizeHost(trimmed), null)
        }
        if (trimmed.indexOf(':', colon + 1) >= 0) return null
        val host = normalizeHost(trimmed.substring(0, colon))
        if (host.isEmpty()) return null
        val p = trimmed.substring(colon + 1).toIntOrNull() ?: return null
        if (p !in 1..65535) return null
        return HostPort(host, p)
    }

    private fun normalizeHost(raw: String): String =
        raw.trim().removePrefix("[").removeSuffix("]").lowercase(Locale.US)

    private fun parseFormBody(body: String): Map<String, String> {
        if (body.isEmpty()) return emptyMap()
        val result = HashMap<String, String>()
        for (part in body.split('&')) {
            if (part.isEmpty()) continue
            val eq = part.indexOf('=')
            if (eq <= 0) continue
            val key = runCatching { URLDecoder.decode(part.substring(0, eq), "UTF-8") }.getOrNull() ?: continue
            val value = runCatching { URLDecoder.decode(part.substring(eq + 1), "UTF-8") }.getOrNull() ?: continue
            if (key !in result) {
                result[key] = value
            }
        }
        return result
    }

    fun installScript(zip: ByteArray, deviceId: String, token: String, host: String, port: Int): String {
        require(SAFE.matches(deviceId) && SAFE.matches(token) && SAFE.matches(host))
        val payload = Base64.getMimeEncoder(76, "\n".toByteArray()).encodeToString(zip)
        return """#!/usr/bin/env bash
# Vision tablet bağlantısı (Linux). Bir kez çalıştırmak yeterli.
set -e
say() { echo "${'$'}1"; command -v notify-send >/dev/null && notify-send "Vision tablet" "${'$'}1" || true; }
trap 'say "Kurulum tamamlanamadı."' ERR
python3 -c 'import PIL' 2>/dev/null || { say "python3-pil paketi eksik."; exit 1; }
DIR="${'$'}HOME/.local/share/vision-media-agent"
CONF="${'$'}HOME/.config/vision-media-agent"
mkdir -p "${'$'}DIR" "${'$'}CONF"
base64 -d > "${'$'}DIR/agent.zip" <<'ZIP'
$payload
ZIP
( umask 077; python3 - "${'$'}CONF/config.json" <<'PY'
import json, socket, sys
json.dump({"device_id": "$deviceId", "device_name": socket.gethostname(), "token": "$token",
           "last_host": "$host", "port": $port}, open(sys.argv[1], "w"))
PY
)
chmod 600 "${'$'}CONF/config.json"
PYTHONPATH="${'$'}DIR/agent.zip" python3 -m vision_media_agent.app
"""
    }

    private fun form(error: String?, csrfToken: String?): String = page(
        """<h1>Tablete bağlan</h1>
<p>Tabletin ekranındaki 6 haneli PIN'i yazın.</p>
<form method="post" action="/bagla">""" +
            (csrfToken?.let { "\n<input type=\"hidden\" name=\"csrf\" value=\"$it\">" }.orEmpty()) +
            """
<input name="pin" inputmode="numeric" pattern="[0-9]{6}" maxlength="6" autofocus required autocomplete="off">
<button>Bağlan</button></form>""" + (error?.let { "<p class=\"e\">$it</p>" }.orEmpty())
    )

    private fun done(script: String): String {
        val data = Base64.getEncoder().encodeToString(script.toByteArray(Charsets.UTF_8))
        return page(
            """<h1>PIN doğru</h1>
<p><a id="d" download="tablete-baglan.sh" href="data:application/x-sh;base64,$data">Bağlantı dosyasını indir</a></p>
<p>İndirilen dosyaya sağ tıklayın: <b>Özellikler</b> içinde <b>program olarak çalıştır</b> iznini açın,
sonra yine sağ tıklayıp <b>Program olarak çalıştır</b> deyin. Bir kez yeterli; uygulamalarınıza ve masaüstüne <b>Vision tablet</b> simgesi eklenir.</p>
<p>Şimdilik yalnızca Linux.</p>
<script>document.getElementById('d').click()</script>"""
        )
    }

    private fun page(content: String): String = """<!doctype html><html lang="tr"><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1"><title>Vision tablet</title>
<style>body{background:#050505;color:#F3EDE0;font:18px/1.5 system-ui,sans-serif;max-width:420px;margin:12vh auto;padding:0 24px}
h1{font-weight:400}input{font-size:32px;letter-spacing:.3em;width:100%;box-sizing:border-box;background:none;color:inherit;border:0;border-bottom:2px solid #C9B37E;padding:8px 0}
button{margin-top:20px;font:inherit;background:#C9B37E;color:#050505;border:0;padding:12px 28px;border-radius:8px}a{color:#C9B37E}.e{color:#E8705F}</style>
$content</html>"""

    companion object {
        internal const val CSRF_TTL_MS = 10 * 60 * 1000L
        internal const val MAX_CSRF_TOKENS = 16
        private const val CSRF_TOKEN_BYTES = 32
        private val SAFE = Regex("^[A-Za-z0-9._:-]+$")
        private val HEX_CHARS = "0123456789abcdef".toCharArray()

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
