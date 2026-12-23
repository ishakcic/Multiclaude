# MultiClaude 2.3 (Bento Tasarım + Güncelleme Düzeltmesi)

## Yenilikler

- Onaylanan koyu **Bento Hero** tasarımı doğrudan `app/src/main/assets/index.html` içine birebir uygulandı:
  - Üstte **MultiClaude** başlığı, açılabilir arama ve ayarlar ikonu
  - Hero kartta aktif/hazır hesap, son aktif/durum alt yazısı, **`● Hazır`** rozeti, **`Sohbete Gir →`** butonu ve ince **`100%`** halkası
  - Yan yana **`Durum (x/y Hazır)`** ve **`Sonraki Sıfırlama`** kutuları (ince ilerleme çubuğuyla)
  - **`Hesaplar`** / **`Tümünü Gör`** bölümü, renkli halkalı hesap satırları, sağa hizalı süre rozetleri
  - Alt kısımda çakışmasız **yüzen hap menü** (`Ana Sayfa`, `Hesaplar`, `Durum & İndirilenler`, `Ayarlar`) ve **`+`** butonu
- `AppUpdateManager.kt` ve `MainActivity.kt` güncellendi:
  - SemVer sürüm karşılaştırması (`isNewerVersion`) — sürüm düşürme hatası önlendi
  - Android 8+ `canRequestPackageInstalls()` izin kontrolü ve ayar ekranına yönlendirme
  - Release notundaki `release.sha256` özetine göre APK bütünlük doğrulaması
  - İmzalı/imzasız APK için açıklayıcı hata mesajı

## Güvenlik ve İmza

Önceki `app/release.jks` bu pakette yoktur. GitHub Actions üzerinden imzalı release APK üretmek için repository Secrets alanına şunları ekleyin:
- `KEYSTORE_BASE64`
- `KEYSTORE_PASSWORD`
- `KEY_ALIAS`
- `KEY_PASSWORD`

## Derleme

```bash
gradle test --no-daemon
gradle lintDebug --no-daemon
gradle assembleDebug --no-daemon
gradle assembleRelease --no-daemon
```
