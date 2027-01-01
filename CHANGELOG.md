# Sürüm notları

Numaralar 2026-12-28'de geriye dönük verildi; ara sürümler ayrı ayrı dağıtılmadı.

## 3.1.1 (2027-01-01)
- Bildirimlerde Tümü, Homelab ve Teams/Mail yeniden başlığın yanında.

## 3.1.0 (2027-01-01)
- Stitch Loop PR 33–62 birleştirildi.
- **Bilgisayar bağlantısı değişti (proto v3):** eşleşme anahtarı artık ağdan açık gitmiyor, iki taraf da birbirini doğruluyor, komutlar imzalı. Eşleşmeler korunur; her bilgisayardaki program tabletin sayfasından yeniden kurulmalı, eski program bağlanamaz.
- Gece teması ve pencereleri tek katmanda toplandı; form pencereleri ortaklaştı; bildirim satırları iki satır başlık ve açılır ayrıntı gösteriyor; tam ekran videoda çıkış düğmesi.
- Önbellekler ve gereksiz yeniden çizimlerin azaltılması (tablet, bilgisayar programı, homelab-api).

## 3.0.3 (2026-12-31)
- Bildirimlerde Tümü, Homelab ve Teams/Mail yazılarının arası açıldı.

## 3.0.2 (2026-12-31)
- Yan menü artık ekranın herhangi bir yerinden soldan sağa kısa bir çekmeyle açılıyor; sola çekme kaldırıldı; yarım kalan çekme alttaki satıra dokunma sayılmıyor (Teams satırı bilgisayarda Teams'i öne getiriyordu).

## 3.0.1 (2026-12-31)
- Gece ve eko modunda ekran artık o kadar kısılmıyor (gece %2 yerine %15, eko %6 yerine %20).
- Yan menü, ekranda sola çekince de açılıyor. İlerleme çubuğu, yana kayan sıralar ve web sayfaları üzerinde hareket onlara kalıyor.

## 3.0.0 (2026-12-31)
- Yan menü artık içeriğin üstüne kayıyor: sol kenardan sağa kaydırınca ya da kenardaki tutamaca dokununca açılır, 6 saniye sonra kapanır.
- Monitör sekmesinde sunucu ayrıntısından listeye dönüş şeridi ve geri tuşu.
- Gece ve eko modunda soluklaştırma yerine okunur kehribar renkler.
- Düğme ve sekmelerde en az 48dp dokunma alanı ve dokunma geri bildirimi.
- Ekran okuyucu etiketleri; servis durumu renge ek olarak şekille (daire, üçgen, halka) ve ölçümlerde uyarı etiketiyle gösteriliyor. Piyasa satırları yukarı/aşağı taşınabiliyor.
- Temalar ortak çizimlere ve tek yazı ölçeğine taşındı.
- Güvenlik: eşleşmiş tabletin adresi sabitlenip kimliği doğrulanıyor, `/bagla` sayfasında CSRF koruması, bağlantı sınırları, kapak indirmede adres ve dosya denetimi.
- Performans: görünmeyen ya da değişmeyen bölümler yeniden çizilmiyor, MagicMirror sahnesi saniyede 30 kare, bilgisayar programında ve homelab API'sinde daha az iş.
- Bilgisayar programının yeni özellikleri için bilgisayarlarda yeniden indirilmesi gerekir.

## 2.20.1 (2026-12-31)
- Tabletten okunan uygulamaların (Teams, Outlook) iş bilgisayarından gelen kopyaları artık listelenmiyor; okunmuş mailler eski satır olarak kalmıyor.

## 2.20.0 (2026-12-31)
- Bağlı bilgisayarlarda "İş / Homelab / İkisi" seçimi yerine her bilgisayarda İş ve Homelab düğmesi var; her biri aynı anda tek bilgisayarda açık olur. "Programı eski, yeniden indir" yazısı kalktı.
- Ayarlar > Bildirimler'deki "İş bilgisayarında okunmamış" satırı kaldırıldı.

## 2.19.1 (2026-12-30)
- Medya ekranında düğmeler ve barlar gizlenince kapak ve yazı ekranın ortasına yumuşakça kayar; görününce eski yerine döner.

## 2.19.0 (2026-12-30)
- İş bilgisayarındaki Teams uygulamasında okunmamış sayısı sıfıra inince tabletteki Teams bildirimleri silinir (yalnız sayı okunur, ileti içeriği değil). Bilgisayar programının yeniden indirilmesi gerekir.

## 2.18.0 (2026-12-30)
- Ayarlar > Bağlı bilgisayarlar: her bilgisayara İş, Homelab ya da İkisi seçilir (varsayılan İkisi). İş: Teams/Outlook bildirimleri ve toplantı durumu; Homelab: bilgisayar sağlığı ve ajanlar. Kapalı rolün verisi bilgisayardan gönderilmez. Daha önce kurulmuş ajan yeniden indirilene kadar göndermeyi sürdürür, tablet atar.

## 2.17.0 (2026-12-30)
- Bildirimler kaynağa göre (Teams, Outlook, Homelab), yapılacaklar "Bugün saatli" ve "Zamanı olunca" diye gruplanıyor; kutular kalktı, ileti tek satır.

## 2.16.1 (2026-12-30)
- Windows bilgisayar tabletin adresinden bağlanabiliyor: PIN sonrası çift tıklanan `tablete-baglan.cmd` iner (yönetici izni ve kurulu Python istemez). Gerçek Windows'ta henüz denenmedi.

## 2.16.0 (2026-12-30)
- Teams/Mail satırlarına "✕" eklendi: bildirim listeden (tabletteki Android bildirimiyle birlikte) elle kaldırılır.

## 2.15.1 (2026-12-30)
- Ajanlar sekmesi beklemeden açılıyor: tablete dönünce son liste hemen görünür, bilgisayar en geç birkaç saniyede yeniden bağlanıp tazeler.

## 2.15.0 (2026-12-30)
- Teams ve Outlook bildirimleri yalnız hafta içi mesai saatlerinde (varsayılan 09.00–18.00) gösterilir; saatler Ayarlar > Bildirimler'de. Uygulamalar arka planda çalışmaya devam eder.
- 2.12.0'daki cihaz sahibi yoluyla kapatma kaldırıldı.

## 2.14.1 (2026-12-30)
- Çalışan ajan kareleri artık yer değiştirmiyor; dokunurken yanlış sohbet açılmıyor.

## 2.14.0 (2026-12-30)
- Ajan karesine dokununca tabletteki Claude uygulamasında o sohbet açılır. Antigravity karesi yalnız uygulamayı açar (tek sohbete giden bir bağlantısı yok).

## 2.13.1 (2026-12-29)
- Claude cevabını bir soruyla bitirdiyse karesi gri yerine sarı kalır (cevap metninden tahmin edilir).

## 2.13.0 (2026-12-29)
- Ajan karakterlerinin sol üstünde durum ışığı: yeşil çalışıyor, sarı seni bekliyor, kırmızı hata, gri bitti.
- Kare başlığı: ajan bir projeye aitse proje adı, düz sohbetse Claude'un verdiği başlık. Aynı projeden iki kare varsa altlarına sohbet başlığı eklenir. Proje adı `~/.config/vision-agent/projects.json` ile değiştirilebilir.

## 2.12.1 (2026-12-29)
- Claude ajan karakteri artık turuncu alev; Antigravity'nin mavi kubbesiyle ateş ve su gibi eş.

## 2.12.0 (2026-12-29)
- Teams ve Outlook yalnız hafta içi mesai saatlerinde (varsayılan 09.00–18.00) açık; dışında tamamen kapatılır. Saatler ve anahtar Ayarlar > Bildirimler'de. E.K.S.E.N'in cihaz sahibi yapılmasını gerektirir; yetki aynı ekrandan bırakılabilir.

## 2.11.1 (2026-12-29)
- Ajan karakterleri artık sabit duruyor; Claude karakteri piksel tarzında yeniden çizildi.

## 2.11.0 (2026-12-29)
- Ajanlar sekmesinde durum yazısı yerine hareketli ve ifadeli karakterler: Claude için turuncu yıldız, Antigravity için süzülen mavi kubbe. Tamamlanan karakterin çevresindeki halka boşalınca kare kalkar.

## 2.10.2 (2026-12-29)
- Başka bir uygulamadayken gelen Teams/Outlook bildirimleri dönünce Bilgi sekmesinde okunmadı noktasını yakar.
- "Metni gizle" açıklaması düzeltildi.

## 2.10.1 (2026-12-29)
- Ajan karelerinde Claude (turuncu) ve Antigravity (mavi) için yeni dolgun simgeler.
- Tamamlanan karede geri sayım var; 5 dakika sonra kendiliğinden kalkar.

## 2.10.0 (2026-12-29)
- Uygulamanın görünen adı her yerde E.K.S.E.N oldu (paket adı aynı, ayarlar ve izinler korunur).
- Ayarlar'a "Bildirimler" sekmesi: bildirim erişimi ve "Metni gizle" buraya taşındı.

## 2.9.1 (2026-12-29)
- Ajanlar sekmesinde her ajan ayrı bir kare: simgesi Claude mu Antigravity mi olduğunu gösterir, seni bekleyen kare kalın çerçevelidir.

## 2.9.0 (2026-12-29)
- Tablete kurulu Teams ve Outlook'un bildirimleri Bilgi sayfasındaki "Teams/Mail" listesinde görünür; satıra dokununca uygulama açılır. Ayarlar'da bildirim erişimi ve "Metni gizle" seçeneği. Bildirimler yalnız bellekte tutulur.

## 2.8.0 (2026-12-29)
- AI sayfasında ikinci sekme: Ajanlar. Bilgisayardaki Claude ve Antigravity işlerinin konu başlığı ve durumu (çalışıyor, bekliyor, tamamladı, hata verdi) görünür; soru ve cevap içeriği gönderilmez.

## 2.7.6 (2026-12-29)
- Gizli Deck ekranı ve ajandaki kodu, eski tasarım taslakları ve çalışma notları kaldırıldı. Ses düğmeleri ve iş bildirimine dokunma aynı çalışıyor.

## 2.7.5 (2026-12-29)
- Kullanılmayan eski medya ekranı, yerel görev deposu, kaynaklar ve kod kaldırıldı. Görünümde değişiklik yok.

## 2.7.4 (2026-12-29)
- İlk kurulumun Görünüm adımındaki simge açıklaması kaydırmadan görünüyor.

## 2.7.3 (2026-12-28)
- Elle stil seçmek "Hava durumuna göre" ve "Gündüz ve akşam" anahtarlarını kapatmıyor. Seçtiğin stil yeni bir yağmur/kar ya da gündüz-akşam dönüşüne kadar kalıyor; yağarken başka stil seçersen o yağışın stili geri gelmiyor.

## 2.7.2 (2026-12-28)
- Ayarlar > Görünüm bölümleri uzun çizgi ve büyük başlıkla ayrıldı.

## 2.7.1 (2026-12-28)
- Uygulama simgesi ilk kurulumun Görünüm adımında da seçilebiliyor.

## 2.7.0 (2026-12-28)
- Yeni uygulama simgesi: eğik eksen üzerinde E, gece ve gün yarıları.
- Ayarlar > Görünüm'den simge seçilebiliyor: Eğik eksen (varsayılan), Gece, Uzun gölge, Şeritler.

## 2.6.4 (2026-12-28)
- Afiş stilinde alttaki çizgi sıradaki iş yazısının üstünden geçmiyor.
- Uygulamalar ekranı, sunucu bağlıyken "Homelab bağlı değil" demiyor.

## 2.6.3 (2026-12-28)
- YouTube'da başka videoya geçince Medya ekranı boşalmıyor; yeni video tanınana kadar önceki görünüyor.

## 2.6.2 (2026-12-28)
- Medya yalnız Spotify'ı ve Chrome'da açık YouTube'u gösterip kontrol ediyor. Bağlı bilgisayarda bağlantı programı yenilenmeli.

## 2.6.1 (2026-12-28)
- Kurulum ekranında stil değiştirip Ayarlar'a dönünce yeni stil hemen uygulanıyor (önceden bir şeye dokunana kadar eskisi kalıyordu).

## 2.6.0 (2026-12-28)
- İlk kurulum ekranı: stil, konum, ağdaki sunucular, bilgisayar bağlantısı ve gece saatleri. Yalnız yeni kurulumda kendiliğinden açılır; Ayarlar > Sistem'den yeniden açılabilir.
- Konum seçimi 81 il ve 973 ilçeyle, aramalı (kurulumda ve Ayarlar'da). Veri: GeoNames, CC BY 4.0.

## 2.5.4 (2026-12-28)
- Sol menü açılınca Afiş'teki turuncu daire artık ezilmiyor; aynı sorun Ay Işığı'ndaki ay ve Kumul'daki güneş için de giderildi.

## 2.5.3 (2026-12-28)
- Açık Kâğıt ilk krem rengine döndü; sıcaklık tabletin göz rahatlığı filtresinden geliyor.

## 2.5.2 (2026-12-28)
- Açık Kâğıt daha koyu kum tonunda: tabletin paneli 2.5.1 rengini de beyaza yakın gösteriyordu.

## 2.5.1 (2026-12-28)
- Açık Kâğıt stili kum rengine çekildi (tablette beyaz görünüyordu).

## 2.5.0 (2026-12-28)
- Stil kendiliğinden değişebiliyor: gün doğumu/batımında gündüz ve akşam stili, istenirse havaya göre (açık, bulutlu, yağmur, kar) ayrı stil. Ayarlar > Görünüm'den açılır, varsayılan kapalı.

## 2.4.0 (2026-12-28)
- Zengin stillerde hareket artık ekran yenilemesiyle eşzamanlı, takılma yok.
- "Otomatik" stil kaldırıldı.
- Eski stiller Ayarlar'da tabletten alınmış görüntüleriyle listeleniyor.
- Piyasaya yalnız kripto ve Borsa İstanbul eklenebiliyor. Bütün Türk hisseleri cihazdaki listeden aranıyor (kod ya da ad, İ/I farkı olmadan); liste haftada bir yenileniyor.
- "PC & Medya" sekmesinin adı "Medya" oldu. Deck uygulamadan şimdilik kaldırıldı.

## 2.3.16 (2026-12-28)
- Bildirim sekmeleri (Tümü/Homelab/İş) geri geldi, başlığın yanında.

## 2.3.15 (2026-12-28)
- Bilgi ekranı: Bildirimler, Yapılacaklar ve Piyasalar aynı hizada başlık ve altında tek uzun sütun. Bildirim sekmeleri (Tümü/Homelab/İş) kaldırıldı.

## 2.3.14 (2026-12-28)
- Dokunulmayınca karartma süresi artık 90 dakika. Ayarlar'da Kapalı, 5, 15, 30, 60, 90, 120 dakika seçilebiliyor.

## 2.3.13 (2026-12-28)
- Kadran, Pano, Kelime Saati ve Yörünge ekranın ortasına alındı (sol taraftaki boşluk giderildi). Yağmur, kar ve yıldızlar sol kenara kadar uzanıyor.

## 2.3.12 (2026-12-28)
- Üç yeni Modern stil: Kadran (24 saatlik halka), Pano (tabela haneleri), Kelime Saati (saati yazıyla söyler). Gece karartmasında sade saat döner.

## 2.3.11 (2026-12-28)
- Zengin (hareketli) stiller: Yörünge, Kuzey Işıkları, Yağmurlu Cam, Kar Yağışı. Hareket yalnız MagicMirror ekranında oynar, gece karartmasında durur.

## 2.3.10 (2026-12-28)
- Gece modu açılıp kapatılınca Monitör anahtarlarının içinin boş görünmesi düzeltildi.

## 2.3.9 (2026-12-28)
- Monitör'de Medya ve Deck artık açma kapama anahtarı; aynı anda tek bilgisayarda açık olur, istenirse ikisi de kapatılabilir.

## 2.3.8 (2026-12-28)
- "Görsel efektler" (Sade / Zengin) ayarı kaldırıldı; stiller Modern ve Eski diye ayrıldı.
- Dört yeni stil: Ay Işığı, Kor, Kumul, Afiş (Ayna ekranında kendi sahneleriyle).

## 2.3.7 (2026-12-28)
- Ayarlar yeniden tasarlandı: bölüm listesi, anında kayıt, yeni tema önizlemeleri.
- Ayarlar'da hazır seçenekler: ağda Homelab, AI ve Hermes taraması; modellerin sunucudan okunması; bulut sağlayıcı ve cevap tarzı seçimi.
- Piyasa listesi: hisse arayıp ekleme, sürükleyip sıralama.
- Medya ve Deck için ayrı bilgisayar seçimi; bütün eşleşmiş bilgisayarlar bağlı kalır.
- Medya ve Deck bilgisayarı Monitör ekranından, adın altındaki seçeneklerle seçilir; "medya bunda" yazısı kalktı.
- Monitör listesi gece modunda kehribar renkle okunur.

## 2.3 (2026-12-27 / 28)
- AI sekmesi üç simge: Homelab (Hermes), Claude, Antigravity.
- Medya ekranı yeni tasarım (kapak rengi zemin), YouTube net kapak.
- Homelab sekmesi "Monitör" oldu; birden çok bilgisayar izlenebiliyor.
- Tarayıcıdan PIN ile bilgisayar bağlama ve çift tıkla açılan bağlantı programı.
- Web görev sayfası, gün şeridinde sürükleyerek zamanlayıcı, bağlı bilgisayar durumu.

## 2.2 (2026-12-27)
- Yeni tasarım dili: Jost, "Açık Kâğıt" ve "Siyah ve Fildişi" temaları, gün şeridi, sol ray.
- Ayna, Bilgi, Homelab, PC & Medya, AI ve Uygulamalar ekranları yenilendi.

## 2.1
- Canlı pil gücü göstergesi, boşta kehribar saat, borsa kapalı saat koruması.
- PC bağlantısında kararlılık ve PIN deneme koruması.

## 2.0.0
- İlk Tab A9 sürümü.
