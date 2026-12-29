# E.K.S.E.N Media Agent (`vision-media-agent`)

Samsung Galaxy Tab 4 10.1 (`SM-T530`) üzerindeki **E.K.S.E.N Android Kiosk** uygulamasının
**Medya** sekmesi için arayüzsüz (headless, tray ikonsuz) arka plan PC medya ajanıdır.

- **Windows:** Windows Runtime SMTC (`GlobalSystemMediaTransportControlsSessionManager`)
- **Linux:** D-Bus MPRIS2 (`org.mpris.MediaPlayer2.*`)
- **Protokol:** `TCP :8765` üzerinden tek satır UTF-8 NDJSON + mDNS (`_vision-media._tcp.local.`)
- **Desteklenmeyen platformlar:** Yalnızca Windows (`win32`) ve Linux (`linux`) desteklenir; macOS kapsam dışıdır.

---

## Gereksinimler

- Python **3.10+**
- `uv` (önerilen) veya standart `python3 -m venv`
- Windows 10/11 (SMTC) veya D-Bus oturumlu Linux masaüstü (MPRIS2)
- Tablet ve PC aynı yerel ağda (LAN / Wi-Fi) olmalıdır (`TCP :8765` çıkışı PC'den tablete doğrudur).

---

## Kurulum (`uv` ile önerilen)

### Linux

```bash
cd media-agent
uv venv .venv --python python3
uv pip install --python .venv/bin/python -e ".[dev]"
```

Veya arka plan servisiyle birlikte otomatik kurulum:

```bash
bash scripts/install-linux.sh
```

### Windows (PowerShell)

```powershell
cd media-agent
uv venv .venv --python python
uv pip install --python .venv\Scripts\python.exe -e ".[dev]"
```

Veya penceresiz Windows Zamanlanmış Görevi (`pythonw.exe`) ile otomatik kurulum:

```powershell
powershell -ExecutionPolicy Bypass -File scripts\install-windows.ps1
```

---

## İlk Eşleştirme (`pair`) ve Çalıştırma (`run`)

1. Tablette **Medya** sekmesini açın; ekranda tabletin yerel `IP:8765` adresi ve 6 haneli tek kullanımlık PIN görünür (5 dakika geçerlidir).
2. PC'de tek seferlik eşleştirme komutunu çalıştırın:

```bash
# Linux
.venv/bin/vision-media-agent pair --pin 482917 --host 192.168.1.42 --name Ev-PC

# Windows
.venv\Scripts\vision-media-agent.exe pair --pin 482917 --host 192.168.1.42 --name Is-PC
```

`--host` verilmezse ajan mDNS (`_vision-media._tcp.local.`) ile tableti otomatik arar ve başarılı bağlantıda IP adresini yapılandırmaya kaydeder.

3. Arka plan ajanını elle başlatmak için:

```bash
# Linux
.venv/bin/vision-media-agent run

# Windows
.venv\Scripts\vision-media-agent.exe run
```

---

## Yapılandırma Dosyası Konumları

| Platform | Yol |
|---|---|
| Linux / POSIX | `~/.config/vision-media-agent/config.json` |
| Windows | `%APPDATA%\vision-media-agent\config.json` |

Saklanan alanlar: `device_id` (UUID4), `device_name`, `token` (64 karakter hex), `last_host`, `port` (`8765`). POSIX sistemlerde dosya izinleri `0600` olarak yazılır.

---

## Arka Plan Servis Yönetimi

- **Linux (`systemd --user`):**
  - Servis dosyası: `~/.config/systemd/user/vision-media-agent.service`
  - Çalıştırılan komut: `.venv/bin/python -m vision_media_agent.cli run`
  - Durum ve loglar:
    ```bash
    systemctl --user status vision-media-agent.service
    journalctl --user -u vision-media-agent.service -f
    ```
- **Windows (Scheduled Task):**
  - Görev adı: `VisionMediaAgent`
  - Çalıştırılan komut: `.venv\Scripts\pythonw.exe -m vision_media_agent.cli run` (penceresiz)
  - Durum / yeniden başlatma:
    ```powershell
    Get-ScheduledTask -TaskName VisionMediaAgent
    Start-ScheduledTask -TaskName VisionMediaAgent
    ```

---

## Sorun Giderme

- **mDNS tableti bulamıyor:** Tablet ağda multicast engeli yaşıyorsa `--host <TABLET_IP>` parametresiyle eşleştirin veya çalıştırın; başarılı ilk bağlantıdan sonra `last_host` otomatik kullanılır.
- **`unauthorized` / eşleştirme sıfırlandı:** Tablet Ayarlarından **Eşleşmiş Medya PC'lerini Sıfırla** seçildiyse tabletteki yeni PIN ile yeniden `vision-media-agent pair --pin <PIN>` çalıştırın.
- **Linux'ta oynatıcı görünmüyor:** Oynatıcının MPRIS2 D-Bus arayüzünü yayınladığından emin olun (`dbus-send` veya `playerctl` ile `org.mpris.MediaPlayer2.*` oturumları).

---

## Testler

```bash
(cd media-agent && .venv/bin/python -m pytest -v)
```
