package com.vision.kiosk.media

import com.vision.kiosk.model.PairResult
import java.net.URLDecoder
import java.util.Base64
import java.util.UUID

/**
 * Tabletin medya adresini tarayıcıda açan PC için PIN sayfası.
 * Doğru PIN, o PC'ye özel kurulum dosyasını (ajan + eşleşme anahtarı) indirir:
 * Windows tarayıcısına çift tıklanan `.cmd`, diğerlerine Linux `.sh`.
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
        port: Int,
        userAgent: String = ""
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
            is PairResult.Success -> Response(
                "200 OK",
                if ("Windows NT" in userAgent) {
                    doneWindows(windowsScript(zip, deviceId, result.token, tabletHost, port))
                } else {
                    done(installScript(zip, deviceId, result.token, tabletHost, port))
                }
            )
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

    /**
     * Yönetici izni ve kurulu Python istemez: python.org'un taşınabilir Python'unu kullanıcının kendi
     * klasörüne açar. PowerShell ve güvenlik ayarı değiştirme yok.
     */
    fun windowsScript(zip: ByteArray, deviceId: String, token: String, host: String, port: Int): String {
        require(SAFE.matches(deviceId) && SAFE.matches(token) && SAFE.matches(host))
        val payload = Base64.getMimeEncoder(76, "\n".toByteArray()).encodeToString(zip)
        return """@echo off
rem E.K.S.E.N tablet baglantisi (Windows). Bir kez cift tiklamak yeterli.
title EKSEN tablet
set "DIR=%LOCALAPPDATA%\EKSEN"
if exist "%DIR%\python\python.exe" goto run
echo Python indiriliyor (python.org, yaklasik 11 MB)...
if not exist "%DIR%\python" mkdir "%DIR%\python"
curl.exe -fL -o "%DIR%\python.zip" $PYTHON_URL || goto fail
tar.exe -xf "%DIR%\python.zip" -C "%DIR%\python" || goto fail
del "%DIR%\python.zip"
:run
"%DIR%\python\python.exe" -c "import sys; exec(open(sys.argv[1], encoding='utf-8').read().split('\n#PY#\n', 1)[1])" "%~f0" || goto fail
pause
exit /b 0
:fail
echo.
echo Kurulum tamamlanamadi. Yukaridaki yaziyi fotograflayip gonderin.
pause
exit /b 1
#PY#
import base64, json, os, socket, subprocess, sys, urllib.request, winreg
from pathlib import Path

PAYLOAD = '''
$payload
'''

root = Path(os.environ["LOCALAPPDATA"]) / "EKSEN"
python = root / "python"
pid_file = root / "agent.pid"

def stop_old():
    if pid_file.exists():
        subprocess.run(["taskkill", "/F", "/FI", "PID eq " + str(int(pid_file.read_text())),
                        "/FI", "IMAGENAME eq pythonw.exe"], capture_output=True)

stop_old()
(root / "agent.zip").write_bytes(base64.b64decode(PAYLOAD))
(python / "python312._pth").write_text("python312.zip\n.\nLib\\site-packages\n..\\agent.zip\nimport site\n")

probe = "import PIL, winrt.windows.media.control, winrt.windows.storage.streams, winrt.windows.foundation.collections"
if subprocess.run([sys.executable, "-c", probe], capture_output=True).returncode != 0:
    print("Gerekli parçalar indiriliyor (pypi.org)...", flush=True)
    get_pip = root / "get-pip.py"
    urllib.request.urlretrieve("https://bootstrap.pypa.io/get-pip.py", get_pip)
    subprocess.run([sys.executable, str(get_pip), "--no-warn-script-location"], check=True)
    subprocess.run([sys.executable, "-m", "pip", "install", "--only-binary=:all:",
                    "--no-warn-script-location", $WINDOWS_PACKAGES], check=True)

config = Path(os.environ["APPDATA"]) / "vision-media-agent" / "config.json"
config.parent.mkdir(parents=True, exist_ok=True)
config.write_text(json.dumps({"device_id": "$deviceId", "device_name": socket.gethostname(),
                              "token": "$token", "last_host": "$host", "port": $port}), encoding="utf-8")

sys.path[:0] = [str(root / "agent.zip")]
import asyncio
from vision_media_agent.app import check_pairing
from vision_media_agent.config import load_config
state = asyncio.run(check_pairing("$host", $port, load_config(config)))
if state not in ("ok", "monitor"):
    sys.exit("Tablete ulaşılamadı ya da eşleşme reddedildi: " + state)

command = [str(python / "pythonw.exe"), "-m", "vision_media_agent.cli", "run"]
with winreg.OpenKey(winreg.HKEY_CURRENT_USER, r"Software\Microsoft\Windows\CurrentVersion\Run", 0,
                    winreg.KEY_SET_VALUE) as key:
    winreg.SetValueEx(key, "EKSEN", 0, winreg.REG_SZ, subprocess.list2cmdline(command))
agent = subprocess.Popen(command, creationflags=0x00000008)  # DETACHED_PROCESS
pid_file.write_text(str(agent.pid))

menu = Path(os.environ["APPDATA"]) / "Microsoft" / "Windows" / "Start Menu" / "Programs"
(menu / "EKSEN tablet kaldir.cmd").write_text(
    "@echo off\n"
    'if exist "%LOCALAPPDATA%\\EKSEN\\agent.pid" for /f "usebackq" %%p in ("%LOCALAPPDATA%\\EKSEN\\agent.pid") do '
    'taskkill /F /FI "PID eq %%p" /FI "IMAGENAME eq pythonw.exe"\n'
    "reg delete HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Run /v EKSEN /f\n"
    "timeout /t 2 >nul\n"
    'rmdir /s /q "%LOCALAPPDATA%\\EKSEN"\n'
    'rmdir /s /q "%APPDATA%\\vision-media-agent"\n'
    'del "%~f0"\n')
print("Tablete bağlandı. Bu pencereyi kapatabilir, indirdiğiniz dosyayı silebilirsiniz.")
""".replace("\n", "\r\n")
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

    private fun doneWindows(script: String): String {
        val data = Base64.getEncoder().encodeToString(script.toByteArray(Charsets.UTF_8))
        return page(
            """<h1>PIN doğru</h1>
<p><a id="d" download="tablete-baglan.cmd" href="data:application/octet-stream;base64,$data">Bağlantı dosyasını indir</a></p>
<p>İndirilen <b>tablete-baglan.cmd</b> dosyasına çift tıklayın. Bir kez yeterli; bundan sonra oturum açınca kendiliğinden bağlanır.
Yönetici izni istemez.</p>
<p>Kurulan: python.org'dan taşınabilir Python ve pypi.org'dan birkaç paket, yalnız sizin kullanıcı klasörünüze.
Kaldırmak için Başlat menüsünde <b>EKSEN tablet kaldir</b>.</p>
<p>Tablete giden: bilgisayar adı, çalan medya ve kapağı, işlemci/bellek/disk/pil durumu, mikrofonu hangi uygulamanın kullandığı,
<b>Teams ve Outlook bildirimlerinin başlık ve metni</b>, varsa yapay zekâ ajanlarının durumu. Yalnızca yerel ağ üzerinden, şifresiz.</p>
<p>Windows ya da şirket güvenliği engellerse zorlamayın.</p>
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
        const val PYTHON_URL = "https://www.python.org/ftp/python/3.12.10/python-3.12.10-embed-amd64.zip"
        val WINDOWS_PACKAGES = (
            listOf("pillow==13.0.0", "winrt-runtime==4.2.1") +
                listOf("Foundation", "Foundation.Collections", "Media", "Media.Control", "Storage.Streams")
                    .map { "winrt-Windows.$it==4!10.0.28000.3231" }
            ).joinToString { "\"$it\"" }
    }
}
