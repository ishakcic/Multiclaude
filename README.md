# MultiClaude 2.2 (Temizlenmiş Sürüm)

Claude hesaplarını Android üzerinde izole WebView profilleriyle (`ProfileStore`) yöneten uygulama.

## Bu sürümde giderilen sorunlar

- Depo içinde unutulan `app/release.jks` ve `app/build.gradle.kts` içindeki sabit parola (`sandbox6x`) kaldırıldı.
- `debug` derlemelerinin `release` anahtarıyla imzalanması düzeltildi.
- `release` derlemelerinde R8 (`isMinifyEnabled = true`, `isShrinkResources = true`) açıldı ve `@JavascriptInterface` için `app/proguard-rules.pro` eklendi.
- Simülasyon olan 4 HTML sayfası (`multiclaude.html`, `multiclaude-konsol.html`, `multiclaude-analitik.html`, `multiclaude-otomasyon.html`) ve `mc-shell.js` köprüsü kaldırıldı; tek, gerçek veriyle çalışan `app/src/main/assets/index.html` paneli bırakıldı.
- `MainActivity.kt` doğrudan `index.html` yükleyecek şekilde güncellendi.
- `.github/workflows/build.yml` ve `pages.yml` temizlendi.

## Önemli güvenlik notu

Eğer önceki `app/release.jks` anahtarını herkese açık bir depoda paylaştıysan **yeni bir keystore oluştur** ve yalnızca GitHub Secrets üzerinden tanımla:

- `KEYSTORE_BASE64`: yeni keystore dosyasının Base64 içeriği
- `KEYSTORE_PASSWORD`
- `KEY_ALIAS`
- `KEY_PASSWORD`

## Yerel derleme

Gradle 8.7 ve JDK 17 ile:

```bash
gradle test --no-daemon
gradle lintDebug --no-daemon
gradle assembleDebug --no-daemon
gradle assembleRelease --no-daemon
```
