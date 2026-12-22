# MultiClaude (Sade Çoklu Hesap Sürümü)

Sadece **izole çoklu `claude.ai` hesapları** için temiz, hızlı ve çökmeyen Android WebView uygulaması.
Sıralı sohbet, API katmanı, CLI, DOM enjeksiyonu ve ekstra servisler kaldırıldı.

## Özellikler
- **İzole Profiller:** Her hesap (`S01`..`S12`) kendi `ProfileStore` çerez ve oturum alanına (`slot_1`, `slot_2`, ...) sahiptir. Mevcut sürümün üzerine kurulduğunda giriş yaptığınız hesaplar korunur.
- **Basit Sayaç:** Limite giren hesaba `+1 sa`, `+2 sa`, `+3 sa`, `+5 sa` veya özel saat (`SS:DD`) sayacı kurabilirsiniz.
- **Minimal İzinler:** Yalnızca `INTERNET` ve `ACCESS_NETWORK_STATE`.
- **Hafif Bellek Yönetimi:** Arka plandaki açık WebView sayısı (2–12) Ayarlar'dan seçilir.

## Derleme
```bash
gradle assembleRelease --no-daemon
```
GitHub Actions (`.github/workflows/build.yml`) mevcut yapıyla doğrudan çalışır ve `app/release.jks` ile imzalı APK üretir.
