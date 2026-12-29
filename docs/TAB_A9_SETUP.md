# Galaxy Tab A9 (8/128 · `SM-X110`) Kurulum ve Debloat Rehberi (`TAB_A9_SETUP.md`)

> **Amaç:** Yeni **Samsung Galaxy Tab A9 8/128 (`SM-X110`)** elinize geçtiğinde yaklaşık **10 dakikada** güvenli, düşük güç tüketimli ve 7/24 masa başı kullanıma hazır **E.K.S.E.N v2.1** kurulumunu tamamlamak.
>
> **Hedef profil:** MediaTek Helio G99 · 8 GB RAM / 128 GB · 8.7" `1340×800` (5:3) · Debloat edilmiş **Stock Samsung One UI** (Android 13–15) · Varsayılan **`Dengeli / Düşük Güç`** profili.

> [!NOTE]
> **Neden Stock One UI (GSI / Linux değil)?** MediaTek Helio G99 için resmi LineageOS desteği yoktur; GSI/özel ROM veya Linux denemelerinde Samsung'un yerleşik **%80 Maksimum Pil Koruması** ve donanımsal video çözücüsü (HW decode) bozulur. Bu nedenle en verimli yol debloat edilmiş Stock Samsung One UI kullanmaktır.

---

## Ön Hazırlık (1 dk)

1. Tablette ilk kurulumu mümkün olduğunca minimal geçin (gereksiz Samsung ek uygulamalarını işaretlemeyin).
2. **Ayarlar → Tablet hakkında → Yazılım bilgileri** yolunda **Yapım numarası** satırına 7 kez dokunup **Geliştirici seçenekleri**'ni açın.
3. **Ayarlar → Geliştirici seçenekleri → USB hata ayıklama** anahtarını açın.
4. Tableti veri destekli kaliteli bir USB kablosuyla Linux (`my-laptop`) makinesine bağlayın ve tablet ekranında çıkan RSA yetkilendirme penceresinde **İzin ver**'i seçin.

> [!NOTE]
> Bu rehberdeki hiçbir adımda gerçek şifre, token veya API anahtarı tutulmaz. Komutlarda `<PIN>`, `<TABLET_IP>` ve `<API_KEY>` gibi yer tutucuları kendi değerlerinizle değiştirin.

---

## Adım 1 — Salt-Okunur ADB Sistem ve Ekran Analizi (1 dk)

Herhangi bir değişiklik yapmadan önce gerçek çözünürlüğü, DPI değerini, Android/One UI sürümünü ve pil durumunu kaydedin:

```bash
adb devices
adb shell getprop ro.product.model
adb shell getprop ro.build.version.release
adb shell getprop ro.build.version.oneui
adb shell wm size
adb shell wm density
adb shell dumpsys battery
```

Ne beklemelisiniz?
- Model: `SM-X110` (Tab A9 Wi-Fi)
- Ekran: `Physical size: 1340x800` (One UI'da genellikle `213` veya `240 dpi` → yaklaşık `1006×601 dp` veya `893×533 dp`).
- One UI sürüm kodu: Örneğin `60000` (One UI 6.0), `60101` (One UI 6.1) veya `70000` (One UI 7).
- E.K.S.E.N v2 kurulduktan sonra aynı ekran ve bellek özetini **Ayarlar → Sistem Tanısı** satırından da canlı görebilirsiniz.

---

## Adım 2 — Pil Koruması (%80), Doze İstisnası ve PC USB Güç Doğrulaması (2 dk)

### 2.1 Samsung One UI Pil Koruması (Maksimum %80)
7/24 prize veya PC'ye bağlı kullanımda pil ömrünü korumak için:
1. **Ayarlar → Pil → Pil koruması** yolunu açın. *(One UI 5.x'te: **Cihaz bakımı → Pil → Diğer pil ayarları → Pili koru**.)*
2. **Maksimum (%80)** seçeneğini etkinleştirin.
3. Tabletin şarjı %80'in üzerindeyse birkaç saat kullanımda %80 civarına inip orada sabitlendiğini gözlemleyin.

### 2.2 Doze / Deep Sleep İstisnası (E.K.S.E.N'in Kesintisiz Çalışması İçin)
Samsung One UI arka planda uygulamaları agresif uyutabilir. E.K.S.E.N'ı istisnaya alın:

```bash
adb shell dumpsys deviceidle whitelist +com.vision.kiosk
```

Doğrulamak için:

```bash
adb shell dumpsys deviceidle whitelist | grep com.vision.kiosk
```

Ayrıca tablet arayüzünde: **Ayarlar → Uygulamalar → E.K.S.E.N → Pil → Kısıtlamasız** seçeneğini işaretleyin (varsa **Ayarlar → Pil → Arka plan kullanım sınırları → Asla uyutulmayan uygulamalar** listesine **E.K.S.E.N** ekleyin).

### 2.3 PC USB Güç Doğrulaması (`dumpsys battery`)
E.K.S.E.N v2 varsayılan olarak **`Dengeli / Düşük Güç`** profiliyle çalışır; ancak PC USB portunun sağladığı akım port tipine göre değişir:

| Port Tipi | Tipik Çıkış Akımı | Masa Başı Kiosk Beklentisi |
|---|---|---|
| **USB-A 2.0** | `~500 mA` (2.5 W) | Sınırda; parlaklık ~%25–35 ve `Dengeli` profille şarjı tutabilir, yoğun videoda yavaş düşebilir. |
| **USB-A 3.0 / 3.1** | `~900 mA` (4.5 W) | `Dengeli` profille çoğunlukla şarjı sabit tutar veya yavaşça doldurur. |
| **USB-C (Anakart / Hub / PD)** | `1.5 A – 3.0 A` (7.5–15 W) | `Dengeli` ve `Zengin Görsel` profillerde rahatça %80'de sabit kalır. |

E.K.S.E.N açıkken (normal masa başı parlaklığında ~%30) şu komutu çalıştırın:

```bash
adb shell dumpsys battery | grep -E "AC powered|USB powered|status|level|current now|temperature|voltage"
```

İpuçları:
- `current now` değerinin işareti ve birimi modele göre **µA** veya **mA** olabilir; birkaç dakika arayla `level` değerinin düşmediğini ve `temperature` değerinin serin kaldığını (`< 38°C`) doğrulayın.
- `USB powered: true` iken `level` sürekli düşüyorsa: kısa/kalın bir veri kablosu deneyin, USB-A 2.0 yerine USB-A 3.0 veya USB-C portuna geçin, parlaklığı düşürün ve E.K.S.E.N'de **`Dengeli / Düşük Güç`** profilinin seçili olduğundan emin olun.

---

## Adım 3 — Güvenli ve Geri Alınabilir Samsung One UI Debloat (2 dk)

Bu yöntem uygulamaları **silmez**; yalnızca kullanıcı profili için devre dışı bırakır (`pm disable-user --user 0`). İstediğiniz an `pm enable` ile geri açabilirsiniz.

> [!CAUTION]
> **DOKUNMA / KORU (DO-NOT-DISABLE) LİSTESİ**
> Aşağıdaki paketleri ve işlevleri **KESİNLİKLE devre dışı bırakmayın**:
>
> | Korunacak Bileşen | Örnek Paket(ler) | Neden Gerekli? |
> |---|---|---|
> | **Samsung Device Care / Pil Koruması** | `com.samsung.android.lool`, `com.samsung.android.sm.*`, `com.samsung.android.battery.*` | **%80 Maksimum Pil Koruması** ve arka plan pil istisnaları bozulur. |
> | **Android System WebView** | `com.google.android.webview` (veya sistemin aktif WebView sağlayıcısı) | `Uygulamalar` sekmesindeki on-demand WebView kartları (Seerr, Onyx, CasaOS, `*arr`) çöker. |
> | **En az 1 Konuşma Tanıma (STT) Servisi** | `com.google.android.googlequicksearchbox`, `com.google.android.tts`, `com.google.android.as` veya Samsung STT | `AI` sekmesindeki **Bas-Konuş (PTT)** ve **TTS sesli okuma** çalışmaz. |
> | **Sistem Ayarları** | `com.android.settings` | Wi-Fi, ekran, USB hata ayıklama ve pil ayarları erişilemez olur. |
> | **SystemUI & Launcher** | `com.android.systemui`, `com.sec.android.app.launcher` | Üst/alt sistem çubuğu, bildirimler ve ana ekran çöker. |
> | **Google Play Hizmetleri / Store** *(kullanıyorsanız)* | `com.google.android.gms`, `com.android.vending` | Jellyfin / Findroid veya STT güncellemeleri için gereklidir. |

### 3.1 Önce Mevcut Sağlayıcıları Doğrulayın

```bash
# Aktif WebView sağlayıcısı
adb shell dumpsys webviewupdate | grep -E "Current WebView|package"

# Kurulu Konuşma Tanıma (RecognitionService) sağlayıcıları
adb shell pm query-services -a android.speech.RecognitionService

# Mevcut etkin paketleri yedek liste olarak kaydedin
adb shell pm list packages -e | sort > /tmp/tab_a9_enabled_packages.txt
```

### 3.2 İsteğe Bağlı Güvenli Devre Dışı Bırakma (Önce Kurulu mu Kontrol Edin)
Aşağıdaki paketler tipik Samsung bloat adaylarıdır; **yalnızca tablette kuruluysa ve kullanmıyorsanız** tek tek devre dışı bırakın:

```bash
# Örnek: Samsung / Microsoft kullanılmayan ek uygulamalar (yalnızca kullanmadıklarınızı seçin)
for pkg in \
  com.microsoft.skydrive \
  com.microsoft.office.outlook \
  com.samsung.android.app.tips \
  com.samsung.android.game.gamehome \
  com.samsung.android.game.gametools \
  com.samsung.android.kidsinstaller \
  com.samsung.android.aremoji \
  com.samsung.android.arzone \
  com.samsung.android.app.spage \
  com.samsung.android.tvplus \
  com.sec.android.app.samsungapps \
  com.samsung.android.voc; do
  if adb shell pm list packages "$pkg" | grep -q "package:$pkg$"; then
    adb shell pm disable-user --user 0 "$pkg"
  fi
done
```

### 3.3 Geri Alma (Re-enable)
Herhangi bir paketi anında eski haline getirmek için:

```bash
adb shell pm enable <PAKET_ADI>
```

---

## Adım 4 — E.K.S.E.N v2 APK ve Native Video Uygulamaları Kurulumu (2 dk)

### 4.1 E.K.S.E.N v2 APK Derleme ve Yükleme
Linux (`my-laptop`) üzerinde depo kökünde:

```bash
cd <proje>
./scripts/build-apk.sh debug --install
```

APK zaten hazırsa doğrudan yüklemek için:

```bash
adb install -r android-kiosk/app/build/outputs/apk/debug/app-debug.apk
```

İlk açılışta E.K.S.E.N'in **Doze istisnasını** (Adım 2.2) uygulamayı kurduktan hemen sonra tekrar çalıştırdığınızdan emin olun:

```bash
adb shell dumpsys deviceidle whitelist +com.vision.kiosk
```

### 4.2 Düşük Güçlü Native Video Uygulamaları
E.K.S.E.N v2'nin **`Uygulamalar`** sekmesi önce kurulu **native** uygulamaları arar; bulursa doğrudan düşük güçle ve donanım hızlandırmalı Direct Play ile başlatır. WebView yalnızca yedek olarak kullanılır.

| Amaç | Önerilen Native Uygulamalar (Paket Adı) | Neden? |
|---|---|---|
| **Jellyfin (`low-level-homelab:8096`)** | **Jellyfin Android** (`org.jellyfin.mobile`) veya **Findroid** (`dev.jdtech.jellyfin`) | Direct Play desteği, WebView/Chromium yükü olmadan minimum ısı ve güç tüketimi. |
| **YouTube** | **NewPipe** (`org.schabi.newpipe`), **PipePipe** (`InfinityLoop1309.NewPipeEnhanced`), **SmartTube** (`com.liskovsoft.smarttubetv` / `.beta`) veya **LibreTube** (`com.github.libretube`) | Sıfır Chromium arka plan yükü, reklamsız ve düşük wattlı native oynatma. |

Kurulum notları:
- **Jellyfin / Findroid:** Google Play veya F-Droid / resmi GitHub APK'sından kurun; sunucu adresi olarak `http://192.168.1.20:8096` tanımlayın ve **Direct Play**'in açık olduğundan emin olun.
- **NewPipe / PipePipe / SmartTube / LibreTube:** Resmi GitHub / F-Droid sürümlerini indirip `adb install -r <DOSYA>.apk` ile kurun.
- E.K.S.E.N **`Uygulamalar`** sekmesini açtığınızda kurulu uygulamalarda yeşil **`Native Hazır`** rozeti görünmelidir.

---

## Adım 5 — E.K.S.E.N PC Agent v2 Kurulumu ve AI Bağlantısı (3 dk)

### 5.1 İş PC (Windows) Kurulumu ve Güvenlik Duvarı
PowerShell'de `media-agent` klasöründe:

```powershell
cd media-agent
powershell -ExecutionPolicy Bypass -File scripts\install-windows.ps1
```

Kurumsal veya kısıtlı Windows Güvenlik Duvarı profillerinde **Özel (Private)** ağ için `TCP :8765` ve mDNS (`UDP :5353`) kurallarını (Yönetici PowerShell) ekleyebilirsiniz:

```powershell
New-NetFirewallRule -DisplayName "E.K.S.E.N PC Agent NDJSON (TCP 8765)" -Direction Inbound -Protocol TCP -LocalPort 8765 -Profile Private -Action Allow
New-NetFirewallRule -DisplayName "E.K.S.E.N PC Agent mDNS (UDP 5353)" -Direction Inbound -Protocol UDP -LocalPort 5353 -Profile Private -Action Allow
```

*(Not: E.K.S.E.N medya tüneli varsayılan olarak PC'den tablete giden `TCP :8765` bağlantısı kurar; kısıtlayıcı kurumsal ortamlarda `Outbound TCP 8765` izninin de açık olduğundan emin olun.)*

**Modem / Router DHCP IP Sabitleme (Önerilir):** Tablet (`SM-X110`), `homelab` (`192.168.1.10`) ve `low-level-homelab` (`192.168.1.20`) için modem arayüzünden MAC adresine göre **statik DHCP IP rezervasyonu** tanımlayın. Böylece yeniden başlatma sonrası mDNS engellense bile bağlantılar kopmaz.

Tablette **PC & Medya** sekmesini açıp ekrandaki `<TABLET_IP>` ve tek kullanımlık 6 haneli `<PIN>` değerini alın, ardından eşleştirin:

```powershell
.venv\Scripts\vision-media-agent.exe pair --pin <PIN> --host <TABLET_IP> --name Is-PC
Start-ScheduledTask -TaskName VisionMediaAgent
```

### 5.2 `my-laptop` (Linux) Kurulumu

```bash
cd <proje>/media-agent
bash scripts/install-linux.sh
.venv/bin/vision-media-agent pair --pin <PIN> --host <TABLET_IP> --name my-laptop
systemctl --user status vision-media-agent.service
```

### 5.3 İş PC Sessiz Teams / Mail Özeti Kontrolü
Windows ajanı `%LOCALAPPDATA%\Microsoft\Windows\Notifications\wpndatabase.db` dosyasını **geçici kopya + salt-okunur SQLite** modunda okur (Windows bildirim servisini kilitlemez). Tablet ekranında:
- **Bilgi** sekmesi → orta sütun **`İş: Teams/Mail`** filtresini seçin.
- Yeni bir Teams veya Outlook bildirimi geldiğinde ses/popup olmadan özet satırı görünmeli; dokunulduğunda İş PC'de ilgili pencere (`focus_teams` / `focus_mail`) öne gelmelidir.

### 5.4 `homelab:8080` (`llama-swap`) AI Bağlantı Kontrolü
1. Tablet ve `homelab` aynı LAN'da olmalıdır (`http://192.168.1.10:8080`).
2. E.K.S.E.N → **Ayarlar → AI Profilleri** bölümünde varsayılan profili kontrol edin:
   - Taban URL: `http://192.168.1.10:8080`
   - API Anahtarı: gerekmiyorsa boş, gerekiyorsa `<API_KEY>`
3. **Bağlantıyı Test Et** ile model listesinin (`/v1/models`) döndüğünü doğrulayın.
4. `AI` sekmesinde bir model seçip kısa bir mesaj göndererek streaming yanıtı kontrol edin.

---

## Adım 6 — Kurulum Sonrası Doğrulama Kontrol Listesi

Tüm maddeleri tek tek işaretleyin:

- [ ] **6 Sekme:** Üst bardan `MagicMirror`, `Bilgi`, `Homelab`, `AI`, `PC & Medya` ve `Uygulamalar` sekmelerine taşma/kesilme olmadan geçiliyor.
- [ ] **Responsive Ölçek:** **Ayarlar → Sistem Tanısı** satırında `E.K.S.E.N v2.0.0`, gerçek `1340×800` piksel ve `dp`/`dpi` değerleri görünüyor; `MagicMirror` saati ekrandan taşmıyor.
- [ ] **4 Tema:** `Obsidyen Enstrüman`, `Sıcak Atölye`, `Klasik MagicMirror` ve `Siber Terminal` (monospace dahil) temiz uygulanıyor.
- [ ] **Görsel Profil:** Varsayılan **`Dengeli / Düşük Güç`** açık; **`Zengin Görsel`** açıldığında `PC & Medya` arka planı yumuşak blur (`RenderEffect`) ve daha akıcı geçişlerle çalışıyor.
- [ ] **Gece Modu:** Açıldığında kök zemin saf `#000000`, saat/tarih sıcak kehribar netliğinde ve diğer kartlar loş sönümlü (`0.18f` / `0.25f`).
- [ ] **Piyasa & Hava:** `Bilgi` sekmesinde Ankara hava durumu ve `Piyasalar` (`USD/TRY`, `EUR/TRY`, `Gram Altın`, `BIST 100`, `BTC/USD`) canlı veya saat damgalı önbellekten geliyor.
- [ ] **AI & Bas-Konuş PTT:** `homelab:8080` (`llama-swap`) streaming yanıt veriyor; mikrofon butonuna ilk basışta izin istenip `tr-TR` dikte çalışıyor; **TTS** anahtarı açıkken yanıt bitiminde okuyor, sekme değişince susuyor.
- [ ] **PC & Medya v2:** Hem `İş PC` hem `my-laptop` bağlanabiliyor; 16:9 video kapakları siyah şeritsiz net görünüyor; `Vol- / Mute / Vol+` butonları çalışıyor.
- [ ] **Sessiz İş Özeti:** `Bilgi → İş: Teams/Mail` satırına dokununca İş PC'de Teams/Mail öne geliyor.
- [ ] **Native Video & WebView Bellek Temizliği:**
  1. `Uygulamalar` sekmesinde Jellyfin ve YouTube kartlarında **`Native Hazır`** rozeti görünüyor ve native uygulamaları açıyor.
  2. Bir web kartını (ör. `Seerr` veya `Onyx`) açıp **`✕ Kapat`**'a basın veya başka sekmeye geçin.
  3. Bilgisayardan bellek kullanımını kontrol edin:
     ```bash
     adb shell dumpsys meminfo com.vision.kiosk | grep -E "TOTAL PSS|Views|WebView"
     ```
     Kapalıyken WebView'un yok edildiğini ve belleğin kararlı seviyeye geri döndüğünü doğrulayın.
- [ ] **Pil ve USB Stabilitesi (Canlı Net Watt):** %80 Pil Koruması açık, Doze istisnası aktif. Farklı PC USB portlarında (USB-A 2.0 / 3.0 / USB-C) üst bardaki **Canlı Net Watt** rozetini (`+W` doluyor / `0.0W · %80` sabit / kırmızı `-W` boşalıyor / `≥38°C` ısınma uyarısı) gözlemleyin ve dokununca detay penceresinin açıldığını doğrulayın.
- [ ] **Android 14 / One UI Klavye (IME Insets):** `AI` sohbet kutusunda ve `Ayarlar` ekranının alt alanlarında klavye açıldığında mesaj giriş çubuğunun ve alt form alanlarının klavyenin üstünde kaldığını doğrulayın.
- [ ] **Boşta Eco Kehribar (10 dk):** 10 dk dokunmadan bırakıldığında (mevcut sekmede kalarak) düşük parlaklık + Kehribar Gece görünümüne geçtiğini, tek dokunuşta uyandığını ve WebView video / AI akışı / klavye açıkken devreye **girmediğini** doğrulayın.
- [ ] **`Settings` Geçişinde Kesintisiz PC Bağlantısı:** `Ayarlar` ekranına girip çıkarken `İş PC` ve `my-laptop` `:8765` bağlantılarının kopmadığını doğrulayın.
- [ ] **`Toplantıda / On Air`:** Aktif mikrofon kullanımında (Teams/Zoom vb.) üst barda sessiz kırmızı **`Toplantıda / On Air`** rozetinin çıktığını doğrulayın.
- [ ] **`llama-swap` `<think>` Katlama ve TTS Atlama:** Qwen / DeepSeek benzeri düşünme üreten modellerde `<think>` bloğunun varsayılan kapalı **`Düşünme sürecini gör ▾`** rozetiyle katlandığını ve TTS'nin yalnızca yanıt metnini okuduğunu doğrulayın.
