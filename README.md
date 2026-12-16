# MultiClaude (Hibrit WebView + Claude API + CLI + APK)

Çoklu izole WebView profili ile `claude.ai` oturumları, **Birleşik Sıralı Sohbet**, doğrudan **Anthropic Claude API** motoru, ortak `core/` katmanı üzerinde **CLI** ve **Web arayüzü**, token optimizasyonu ve Android Keystore güvenli anahtar kasası.

## Mimari
- `core/`: Web, APK ve CLI tarafından paylaşılan sıfır bağımlılıklı ortak çekirdek (`claude-client.js`, `token-optimizer.js`, `key-manager.js`, `config.js`, `stats.js`, `auth.js`, `chat-service.js`).
- `cli/`: Cross-platform Node.js CLI (`multiclaude` / `myapp`) ve yerel web sunucusu (`serve.mjs`).
- `app/`: Android Kotlin + WebView uygulaması (`SecureVault.kt` ile Android Keystore AES-256-GCM şifreli API anahtarı saklama).

## Token Optimizasyonu (Ölçülen Örnek)
5 turlu, iki adet 90 satırlık Kotlin kod bloğu içeren örnek sohbette:
- **Önce (Ham Bağlam):** `2.343` giriş tokenı
- **Sonra (İlk İstek — `eco` mod + kod sıkıştırma):** `135` giriş tokenı (**%94.2 tasarruf**) + sistem talimatında `cache_control: ephemeral`
- **Tekrarlayan İstek (ResponseCache):** `0` API tokenı (**%100 tasarruf**)

## Çalıştırma Adımları

### 1. CLI (Node.js >= 18)
```bash
npm link                  # veya doğrudan: npx . <komut>
multiclaude login
multiclaude api-key add --label "Kişisel"
multiclaude api-key test
multiclaude chat "Merhaba, kısaca özetle" --compare
multiclaude stats
multiclaude config set contextMode smart
multiclaude cache clear
```

### 2. Web Arayüzü (Tarayıcı)
```bash
npm run web               # http://127.0.0.1:4173/ adresinde açılır
```
- **Ayarlar > Claude API Anahtarı** bölümünden anahtarınızı ekleyin, **Test Et** ile doğrulayın.
- Tarayıcıda parola girilirse anahtar **WebCrypto (PBKDF2 + AES-GCM)** ile şifrelenir; parola girilmezse yalnızca geçici `sessionStorage` kullanılır (`localStorage` kullanılmaz).

### 3. Android APK Derleme
```bash
gradle assembleRelease --no-daemon
```
Derleme sırasında `app/build.gradle.kts` içindeki `syncCoreToAssets` görevi `core/*.js` dosyalarını otomatik olarak `app/src/main/assets/core/` altına kopyalar. APK içinde API anahtarları **Android Keystore (`SecureVault.kt`)** ile saklanır.

## Testler
```bash
npm test
```
