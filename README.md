# MultiClaude
Çoklu izole WebView profili ile `claude.ai` oturumları, **Birleşik Sıralı Sohbet (Unified Chat)**, otomatik limit algılama ve hesap devri, bildirim geçmişi, yüzen pencere, 12 slotlu widget, hızlı ayarlar kutucuğu, Termux terminal köprüsü ve uygulama içi güncelleme.

## Öne Çıkan Özellikler
- **Birleşik Sıralı Sohbet:** Tek bir sohbet penceresinden tüm hesaplara sırayla (Round-Robin), en az kullanılan hesaba göre veya sabit hesapla mesaj gönderin. Bir hesap limite takılırsa otomatik olarak sıradaki müsait hesaba geçer ve bağlamı koruyarak devam eder.
- **İzole WebView Profilleri:** Her slot kendi çerez ve yerel depolama alanına (`ProfileStore`) sahiptir. Bellek koruması için arka plandaki WebView'ler LRU havuzu ile yönetilir.
- **Çevrimdışı Hazır Arayüz:** Harici CSS/CDN bağımlılığı olmadan tamamen yerel çalışır.
- **Tam Ekran Araçları:** Sayfa içi arama, masaüstü/mobil görünüm geçişi, prompt şablonları, Markdown dışa aktarma.

## GitHub'da derleme
1. Bu klasörün içeriğini (gizli `.github` dahil) PRIVATE bir repoya yükle, dal `main`.
2. Actions > "Build APK" çalışır. Sonunda hem Artifacts'a APK yüklenir hem de Releases'ta `v2.<no>` sürümü oluşur.
3. APK sabit anahtarla (`app/release.jks`) imzalıdır: yeni sürüm eskisinin üzerine veri kaybetmeden kurulur.

## Uygulama içi güncelleme
Ayarlar > Güncelleme: depo adını (`kullanıcı/depo`) yaz. Özel depo için yalnızca `Contents: read` yetkili bir GitHub anahtarı gerekir.

## Tasker / MacroDroid
Ayarlar > "Dış uygulama bağlantısı" bölümünde gizli anahtar ve `com.multiclaude.*` örnek intent'leri yer alır.

## Termux
F-Droid'den Termux kur, Terminal ekranındaki tek seferlik kurulum komutunu çalıştır.
