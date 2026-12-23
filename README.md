# MultiClaude 2.1

Claude hesaplarını Android üzerinde izole WebView profilleriyle yönetir. Her hesap kendi oturum/çerez alanına sahiptir; uygulama hesap kartlarını, limit sayaçlarını, bildirimleri ve indirmeleri tek panelden yönetir.

## Öne çıkan özellikler

- 1–12 adet izole Claude hesabı
- Hesap arama, durum filtresi ve sıralama
- Kart, kompakt ve liste görünümleri
- Limit algılama ve otomatik yenileme sayacı
- Türkçe, İngilizce, Almanca, Fransızca ve İspanyolca süre biçimleri
- Yenileme bildirimleri ve boot sonrası alarm geri yükleme
- Uygulama kilidi ve ekran görüntüsü koruması
- RAM’e göre açık WebView sayısını ayarlama
- HTTP, blob ve data URL indirmeleri
- DownloadManager tamamlanma takibi
- İndirme geçmişi, tekrar deneme, açma ve paylaşma
- Ayar/hesap kartı yedeğini panoya alma ve geri yükleme
- WebView renderer çökmesinde slot bazlı kurtarma
- LimitScanner ve temel durum testleri

## Yeni arayüz

Uygulama artık dört sayfalık yeni arayüzle açılır (`app/src/main/assets/`):

| Sayfa | İçerik |
|---|---|
| `multiclaude.html` | Hesap merkezi |
| `multiclaude-konsol.html` | Konsol |
| `multiclaude-analitik.html` | Analitik |
| `multiclaude-otomasyon.html` | Otomasyon hattı |
| `klasik.html` | Önceki panel: oturumlar, sayaçlar, indirmeler, ayarlar |

Sayfalar arasında ekranın sağ kenarındaki `‹` sekmesiyle geçilir. Açılış ekranı aynı menüden **Yeni** veya **Klasik** seçilebilir.
`mc-shell.js`, cihazdaki gerçek hesap yuvalarını yeni sayfalara yansıtır (ad, limit sayacı, giriş durumu).

**Gerçek olan:** hesap yuvaları, Claude oturumları, limit sayaçları, indirmeler, ayarlar.
**Simülasyon olan:** Konsol yanıtları, kullanım sayıları ve grafikler, raporlar, otomasyon çalıştırmaları, API anahtarları.

Web sürümü: `Settings → Pages → Source: GitHub Actions`, ardından **Web sitesini yayınla** workflow'unu çalıştırın.

## İmza anahtarı uyarısı

`app/release.jks` ve parolası depoda bulunuyor. Depo herkese açıksa bu anahtarla herkes uygulamanızın üzerine kurulabilen bir APK imzalayabilir. Depoyu gizli tutun veya yeni bir anahtar oluşturup GitHub Secrets'a taşıyın (yeni anahtara geçince mevcut kurulumlar kaldırılıp yeniden kurulmalıdır).

## GitHub’da derleme

1. Bu klasörü GitHub’da yeni bir repository’ye yükleyin.
2. `Actions` sekmesinden `Build MultiClaude` workflow’unu çalıştırın.
3. `MultiClaude-apks` artifact’inden APK’ları indirin.

Workflow, imza anahtarı olmadan debug ve unsigned release APK üretebilir. Mağazaya veya mevcut imzalı uygulamanın üzerine kurulacak release APK için repository secrets ekleyin:

- `KEYSTORE_BASE64`: keystore dosyasının Base64 içeriği
- `KEYSTORE_PASSWORD`
- `KEY_ALIAS`
- `KEY_PASSWORD`

Base64 oluşturma örneği:

```bash
base64 -w 0 multiclaude-release.jks > keystore.base64.txt
```

Keystore veya parola kaynak koda eklenmemelidir. `*.jks` ve `*.keystore` dosyaları `.gitignore` içindedir.

## Yerel derleme

Makinede Gradle 8.7 ve JDK 17 bulunuyorsa:

```bash
gradle test --no-daemon
gradle lintDebug --no-daemon
gradle assembleDebug --no-daemon
gradle assembleRelease --no-daemon
```

## Yedekleme güvenliği

Yedek yalnızca hesap kartı bilgilerini ve uygulama ayarlarını içerir; Claude oturum çerezlerini içermez. Yedek JSON’unu herkese açık kanallarda paylaşmayın.

## Proje yapısı

- `MainActivity.kt`: dashboard, uygulama kilidi ve native–WebView köprüsü
- `SessionManager.kt`: izole WebView oturumları
- `SlotPrefs.kt`: kalıcı hesap/ayar durumu ve yedekleme
- `LimitScanner.kt`: limit ve giriş durumu algılama
- `DownloadHandler.kt`: indirme, blob ve paylaşım işlemleri
- `Alarms.kt`: yenileme alarmı yönetimi
- `app/src/main/assets/`: arayüz sayfaları ve `mc-shell.js` köprüsü
