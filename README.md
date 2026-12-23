# MultiClaude 2.4 (Bento + Günlük/Haftalık Kısıtlama Analitiği + Ayrı APK Artifactleri)

## Yenilikler

- **Ayrı APK artifactleri (`.github/workflows/build.yml`):**
  - `MultiClaude-debug-apk` (`app/build/outputs/apk/debug/*.apk`)
  - `MultiClaude-release-apk` (`app/build/outputs/apk/release/*.apk`)
- **Gerçek Günlük & Haftalık Kısıtlama Takibi (`SlotPrefs.kt`):**
  - Son 14 günün kalıcı kısıtlama geçmişi (`limitDailyHistory`)
  - `totalHitsToday`, `totalHitsWeek`, hesap bazlı `limitHitsWeek` ve 7 günlük `weeklyBars`
- **Daha Şık Modern Arayüz (`app/src/main/assets/index.html`):**
  - Yumuşak sekme geçiş animasyonları
  - **Durum** sekmesinde **Günlük Kısıtlama** ve **Haftalık Kısıtlama** cam KPI kartları
  - Modern **Son 7 Gün** sütun grafiği (bugünkü sütun terracotta parlak vurgulu)
  - **Hesap Bazlı Kısıtlama** listesi (`bugün` / `hafta` rozetleri + ortalama yenilenme süresi)
- Önceki sürümdeki `AppUpdateManager.kt` SemVer, `canRequestPackageInstalls()` ve SHA-256 doğrulama düzeltmeleri korunur.

## Derleme

```bash
gradle test --no-daemon
gradle lintDebug --no-daemon
gradle assembleDebug --no-daemon
gradle assembleRelease --no-daemon
```
