# MultiClaude 2.5

Tüm güncel özellikler, düzeltmeler ve yardımcılar tek pakette:

- Onaylanan koyu **Bento** arayüzü (`app/src/main/assets/index.html`)
- Gerçek **Günlük & Haftalık** kısıtlama takibi (`SlotPrefs.kt` + 7 günlük grafik)
- Güncelleme düzeltmeleri (`AppUpdateManager.kt`: SemVer, `canRequestPackageInstalls()`, SHA-256)
- Ayrı **Debug** ve **Release** APK artifactleri (`.github/workflows/build.yml`)
- Tek seferlik **Generate Keystore** workflow’u (`.github/workflows/generate-keystore.yml`)

## İlk İmzalama (Public Repo)

1. `Actions → Generate Keystore (Tek Seferlik)` çalıştırın.
2. `MultiClaude-KEYSTORE-HEMEN-SIL` artifact’ini indirip çalıştırmayı **hemen silin**.
3. `Settings → Secrets and variables → Actions` altına `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD` ekleyin.
4. `Build MultiClaude` çalıştırıp imzalı `MultiClaude-release-apk` dosyasını kurun.
