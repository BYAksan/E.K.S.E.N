




<p align="center">
  <img src="docs/assets/eksen-banner.png" alt="E.K.S.E.N: Etkileşimli Kontrol ve Sistem Erişim Noktası" width="100%" />
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Platform-Android%208%2B-3DDC84?style=for-the-badge&logo=android&logoColor=white" alt="Android 8 ve üstü" />
  <img src="https://img.shields.io/badge/Uygulama-Kotlin-7F52FF?style=for-the-badge&logo=kotlin&logoColor=white" alt="Kotlin" />
  <img src="https://img.shields.io/badge/Servisler-Python%203.10%2B-3776AB?style=for-the-badge&logo=python&logoColor=white" alt="Python 3.10 ve üstü" />
  <img src="https://img.shields.io/badge/Cihaz-Galaxy%20Tab%20A9-1428A0?style=for-the-badge&logo=samsung&logoColor=white" alt="Samsung Galaxy Tab A9" />
  <img src="https://img.shields.io/badge/S%C3%BCr%C3%BCm-2.7.6-F59E0B?style=for-the-badge" alt="Sürüm 2.7.6" />
</p>

<p align="center">
  <strong>Masanın köşesinde sürekli açık duran bir Android tablet uygulaması:</strong> saat, hava, piyasa, yapılacaklar, evdeki sunucu ve bilgisayarda çalan müzik.
</p>

<p align="center">
  <a href="#saat-ekranı">Ekranlar</a> · <a href="#stiller">Stiller</a> · <a href="#derleme-ve-kurma">Kurulum</a> · <a href="#güvenlik">Güvenlik</a> · <a href="CHANGELOG.md">Sürüm notları</a>
</p>

---

## Tanıtım videosu

https://github.com/user-attachments/assets/1d26fcce-0a84-4b46-9a60-e6132bf6ec5d

---

## Öne çıkan özellikler

| Özellik | Açıklama |
|---|---|
| **Saat ve gün cetveli** | Ortada saat; altta aydınlık saatler, beklenen yağmur ve sıradaki işler. |
| **Gece görünümü** | Seçtiğin saatlerde ekran siyaha, her şey kehribar rengine döner. |
| **Bilgi ekranı** | Hava, bildirimler, yapılacaklar ve piyasa tek ekranda. |
| **Medya kumandası** | Bilgisayardaki Spotify ve YouTube'u tabletten yönetirsin. |
| **Monitör** | Sunucu ve bilgisayarların işlemci, bellek ve disk durumu. |
| **On yedi stil** | Elle seçilir ya da güne ve havaya göre kendiliğinden değişir. |

Aşağıdaki bütün görüntüler Samsung Galaxy Tab A9'dan alındı; yapılacaklar, bildirimler, şarkı ve bilgisayar adı örnek veridir.

![Saat ekranı: tarih, hava, saat ve alttaki gün cetveli](docs/screenshots/ayna.png)

---

## Saat ekranı

Ortada saat, üstte tarih ve hava. Alttaki cetvel günün tamamıdır: aydınlık saatler renkli, yağmur beklenen saatlerin üstünde küçük çubuklar, sıradaki işler de cetvelin üzerinde nokta olarak durur.

Gece saatlerinde ekran siyaha döner ve her şey kehribar rengine geçer. Saat aralığını sen belirlersin, istersen soldaki menüden elle açarsın. Dokunulmadan uzun süre kalınca da aynı loş görünüme geçer (varsayılan 90 dakika).

![Gece görünümü](docs/screenshots/gece.png)

Menü kendiliğinden gizlenir; ekrana dokununca soldan gelir. Kablo yanlış tarafta kaldıysa oradaki düğmeyle ekran 180 derece çevrilir.

## Bilgi

Hava durumu, bildirimler, yapılacaklar ve piyasa tek ekranda. Yapılacaklar ve bildirimler evdeki sunucudan gelir; tablette yalnızca okunur. Piyasa listesine döviz, altın, kripto ve Borsa İstanbul hisseleri eklenebilir; bir satıra dokununca grafik ve TL çevirici açılır.

![Bilgi ekranı](docs/screenshots/bilgi.png)

## Medya

Bilgisayarda Spotify ya da Chrome'da YouTube çalarken kapağı, adı ve süresi tablete düşer. Duraklatma, parça atlama, ileri sarma ve ses buradan yapılır.

![Medya ekranı](docs/screenshots/medya.png)

## Monitör

Evdeki sunucu ve bağlı bilgisayarlar alt alta: işlemci, bellek ve disk; sunucuda ayrıca sıcaklık, dizüstünde pil. Birden fazla bilgisayar aynı anda bağlı kalabilir; müziğin hangisinden geleceğini adının altındaki anahtarla seçersin.

![Monitör ekranı](docs/screenshots/monitor.png)

Sunucu satırına dokununca ayrıntısı, servislerin durumu ve izin verilmiş birkaç işlem düğmesi açılır.

![Sunucu ayrıntısı](docs/screenshots/monitor-homelab.png)

## AI ve uygulamalar

AI sekmesinde üç kapı var. **Homelab**, kendi sunucundaki Hermes panelini ya da OpenAI uyumlu bir modelle yerel sohbeti açar (bas-konuş ve sesli okuma ile). **Claude** ve **Antigravity** tablette kurulu resmi uygulamaları başlatır.

![AI sekmesi](docs/screenshots/ai.png)

Uygulamalar sekmesi Jellyfin ve YouTube için tablette kurulu uygulamayı açar. **Tara** ile sunucuda açık olan web servisleri bulunup listeye eklenir; kendi kısayollarını da ekleyebilirsin.

## Stiller

On yedi görünüm var. Stil elle seçilir; istenirse gün doğumu ve batımında ya da havaya göre kendiliğinden değişir. Otomatik geçiş açıkken elle başka bir stil seçersen anahtarlar kapanmaz: seçtiğin stil yeni bir yağmur ya da kar başlayana kadar kalır, yağarken yaptığın seçim de o yağış boyunca korunur. "Gündüz ve akşam" açıksa gün dönümü de seçimi bitirir.

![Modern stiller](docs/screenshots/stiller-modern.png)

Hareketli stillerde animasyon yalnızca saat ekranında oynar, gece görünümünde durur.

<table>
  <tr>
    <td width="50%" align="center"><img src="docs/gifs/yorunge.gif" alt="Yörünge stili, hareketli" width="100%"><br>Yörünge</td>
    <td width="50%" align="center"><img src="docs/gifs/kuzey-isiklari.gif" alt="Kuzey Işıkları stili, hareketli" width="100%"><br>Kuzey Işıkları</td>
  </tr>
  <tr>
    <td width="50%" align="center"><img src="docs/gifs/yagmurlu-cam.gif" alt="Yağmurlu Cam stili, hareketli" width="100%"><br>Yağmurlu Cam</td>
    <td width="50%" align="center"><img src="docs/gifs/kar-yagisi.gif" alt="Kar Yağışı stili, hareketli" width="100%"><br>Kar Yağışı</td>
  </tr>
</table>

<details>
<summary>Eski stiller</summary>

![Eski stiller](docs/screenshots/stiller-eski.png)

</details>

## Uygulama simgesi

Dört simge var; ilk kurulumun ilk adımında ya da Ayarlar → Görünüm'ün altında seçilir. Varsayılan **Eğik eksen**. Android değiştirirken uygulamayı kapatabilir ya da ana ekrandaki kısayolu kaldırabilir.

![Dört uygulama simgesi](docs/assets/simgeler.png)

## Kurulum ve ayarlar

Uygulama ilk açılışta beş adımda stil, konum (81 il, 973 ilçe), ağdaki sunucular, bilgisayar bağlantısı ve gece saatlerini sorar. Sonradan hepsi Ayarlar'dan değiştirilir. Ağdaki sunucular taranıp listelenir, adres ezberlemek gerekmez.

| İlk kurulum | Ayarlar |
|---|---|
| ![İlk kurulum](docs/screenshots/kurulum.png) | ![Ayarlar](docs/screenshots/ayarlar.png) |

## Parçalar

| Klasör | Ne yapar | Gerekli mi |
|---|---|---|
| `android-kiosk/` | Tabletteki uygulama (Kotlin, Android 8 ve üstü) | Evet |
| `media-agent/` | Bilgisayardaki küçük bağlantı programı (Python, Linux ve Windows) | Medya ve bilgisayar izleme için |
| `homelab-api/` | Evdeki sunucuda çalışan servis (Python, FastAPI) | Sunucu, bildirim ve yapılacaklar için |

Sunucu ve bilgisayar olmadan da saat, hava, piyasa ve stiller çalışır.

Uygulama tablette ve kodda henüz eski çalışma adıyla, **Vision** olarak geçiyor.

## Derleme ve kurma

JDK 17, Android SDK 34 ve Python 3.10+ gerekir. Uygulama, bilgisayar bağlantı programını APK'nın içine paketlediği için önce onun sanal ortamı hazırlanmalı:

```bash
cd media-agent
python3 -m venv .venv
.venv/bin/pip install -e .
cd ..
```

Sonra tableti USB hata ayıklama açık halde bağlayıp:

```bash
./scripts/build-apk.sh debug --install
```

Varsayılan adres ve konum vermek istersen `.env.example` dosyasını proje klasörünün dışındaki `../ozel/.env` konumuna kopyalayıp düzenle. Zorunlu değil.

### Bilgisayar bağlamak

Linux'ta: tablette **Monitör → + Bilgisayar ekle** ekranındaki adresi bilgisayarın tarayıcısında aç, PIN'i yaz, inen dosyayı bir kez çalıştır. `python3-pil` paketi kurulu olmalı.

Windows'ta: [bağlantı programının belgesindeki](media-agent/README.md) adımları izle.

### Sunucu servisi

```bash
cd homelab-api
cp .env.example .env    # HOMELAB_API_KEY için uzun, rastgele bir değer yaz
docker compose up -d --build
```

Adresi ve anahtarı tablette Ayarlar → Homelab'e gir. Ayrıntılar [homelab-api belgesinde](homelab-api/README.md).

## Testler

Birim testleri:

```bash
(cd android-kiosk && ./gradlew testDebugUnitTest)
(cd media-agent && .venv/bin/pip install -e ".[dev]" && .venv/bin/python -m pytest)
```

Sunucu servisinin testleri için `homelab-api` içinde bir sanal ortam kurup:

```bash
cd homelab-api
python3 -m venv .venv
.venv/bin/pip install -r requirements.txt
.venv/bin/python -m pytest
```

Uçtan uca testler `tests/e2e` içinde. Gradle'ı da çalıştırdıkları için JDK 17 ve Android SDK ister; medya ajanının sanal ortamı (yukarıdaki komut) kurulu olmalı.

> Dikkat: Bu klasörde bağlı tablete APK kuran ve ekrana dokunan canlı testler de var. Tablete dokunmadan çalıştırmak için `-m "not adb"` ekle.

```bash
media-agent/.venv/bin/python -m pytest tests/e2e -m "not adb"
```

## Güvenlik

- Tabletten sunucuya ya da bilgisayara serbest komut gönderilemez. Sunucu yalnızca kendi listesindeki işlemleri çalıştırır.
- Sunucu istekleri API anahtarı ister. Bilgisayarlar tek kullanımlık PIN ile eşleşir.
- Bağlantılar ev ağında **şifresiz** (HTTP ve TCP) kurulur. Güvenmediğin bir ağda kullanma, servisleri internete açma.

## Dış kaynaklar ve lisans

Hava durumu [Open-Meteo](https://open-meteo.com/), piyasa verisi Yahoo Finance üzerinden alınır; Borsa İstanbul hisse listesi TradingView'den yenilenir. İl ve ilçe listesi [GeoNames](https://www.geonames.org/) verisinden üretildi ([CC BY 4.0](https://creativecommons.org/licenses/by/4.0/)).

Kod [PolyForm Noncommercial 1.0.0](LICENSE) ile lisanslıdır: ticari olmayan kullanım serbest, ticari kullanım izne bağlıdır.
