package com.vision.kiosk.media

import com.vision.kiosk.model.PairResult
import java.net.URLDecoder
import java.util.Base64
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
    private val newDeviceId: () -> String = { "web-" + UUID.randomUUID() }
) {
    data class Response(val status: String, val html: String)

    /** [tabletHost] ve [port] soketten gelir; istek başlıklarından alınmaz. */
    fun handle(
        method: String,
        path: String,
        body: String,
        remoteIp: String,
        tabletHost: String,
        port: Int
    ): Response {
        if (method == "GET" && path == "/") return Response("200 OK", form(null))
        if (method != "POST" || path != "/bagla") return Response("404 Not Found", form(null))
        val zip = agentZip() ?: return Response("500 Internal Server Error", form("Kurulum dosyası bulunamadı."))
        val pin = body.split('&')
            .firstOrNull { it.startsWith("pin=") }
            ?.let { runCatching { URLDecoder.decode(it.substring(4), "UTF-8") }.getOrNull() }
            ?.filter { it.isDigit() }
            .orEmpty()
        val deviceId = newDeviceId()
        return when (val result = pair(pin, deviceId, remoteIp)) {
            is PairResult.Success -> Response("200 OK", done(installScript(zip, deviceId, result.token, tabletHost, port)))
            is PairResult.Error -> Response("403 Forbidden", form("PIN yanlış ya da süresi dolmuş. Tabletteki güncel PIN'i yazın."))
        }
    }

    fun installScript(zip: ByteArray, deviceId: String, token: String, host: String, port: Int): String {
        require(SAFE.matches(deviceId) && SAFE.matches(token) && SAFE.matches(host))
        val payload = Base64.getMimeEncoder(76, "\n".toByteArray()).encodeToString(zip)
        return """#!/usr/bin/env bash
# E.K.S.E.N tablet bağlantısı (Linux). Bir kez çalıştırmak yeterli.
set -e
say() { echo "${'$'}1"; command -v notify-send >/dev/null && notify-send "E.K.S.E.N tablet" "${'$'}1" || true; }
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

    private fun form(error: String?): String = page(
        """<h1>Tablete bağlan</h1>
<p>Tabletin ekranındaki 6 haneli PIN'i yazın.</p>
<form method="post" action="/bagla">
<input name="pin" inputmode="numeric" pattern="[0-9]{6}" maxlength="6" autofocus required autocomplete="off">
<button>Bağlan</button></form>""" + (error?.let { "<p class=\"e\">$it</p>" }.orEmpty())
    )

    private fun done(script: String): String {
        val data = Base64.getEncoder().encodeToString(script.toByteArray(Charsets.UTF_8))
        return page(
            """<h1>PIN doğru</h1>
<p><a id="d" download="tablete-baglan.sh" href="data:application/x-sh;base64,$data">Bağlantı dosyasını indir</a></p>
<p>İndirilen dosyaya sağ tıklayın: <b>Özellikler</b> içinde <b>program olarak çalıştır</b> iznini açın,
sonra yine sağ tıklayıp <b>Program olarak çalıştır</b> deyin. Bir kez yeterli; uygulamalarınıza ve masaüstüne <b>E.K.S.E.N tablet</b> simgesi eklenir.</p>
<p>Şimdilik yalnızca Linux.</p>
<script>document.getElementById('d').click()</script>"""
        )
    }

    private fun page(content: String): String = """<!doctype html><html lang="tr"><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1"><title>E.K.S.E.N tablet</title>
<style>body{background:#050505;color:#F3EDE0;font:18px/1.5 system-ui,sans-serif;max-width:420px;margin:12vh auto;padding:0 24px}
h1{font-weight:400}input{font-size:32px;letter-spacing:.3em;width:100%;box-sizing:border-box;background:none;color:inherit;border:0;border-bottom:2px solid #C9B37E;padding:8px 0}
button{margin-top:20px;font:inherit;background:#C9B37E;color:#050505;border:0;padding:12px 28px;border-radius:8px}a{color:#C9B37E}.e{color:#E8705F}</style>
$content</html>"""

    private companion object {
        val SAFE = Regex("^[A-Za-z0-9._:-]+$")
    }
}
