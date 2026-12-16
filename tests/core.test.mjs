import test from 'node:test';
import assert from 'node:assert/strict';
import {
  compactCodeText,
  measureOptimization,
  optimizeContext,
  optimizeSystemPrompt,
  ResponseCache,
  selectModel,
} from '../core/token-optimizer.js';
import { maskSecret, sendClaudeMessage } from '../core/claude-client.js';
import { KeyManager, maskApiKey } from '../core/key-manager.js';
import { AuthManager } from '../core/auth.js';
import { ConfigManager } from '../core/config.js';
import { StatsManager } from '../core/stats.js';
import { ChatService } from '../core/chat-service.js';
import { MODELS } from '../core/constants.js';

class MemoryStorage {
  constructor() { this.map = new Map(); }
  async getItem(k) { return this.map.has(k) ? this.map.get(k) : null; }
  async setItem(k, v) { this.map.set(k, String(v)); }
  async removeItem(k) { this.map.delete(k); }
}

class MemorySecretStorage {
  constructor() { this.items = []; }
  async saveKey(entry, rawKey) {
    this.items.forEach((x) => { x.active = false; });
    this.items.push({ ...entry, active: true, secret: rawKey });
  }
  async listKeys() { return this.items.map(({ secret, ...m }) => m); }
  async removeKey(id) {
    const before = this.items.length;
    this.items = this.items.filter((x) => x.id !== id);
    return this.items.length !== before;
  }
  async setActiveKey(id) {
    let found = false;
    for (const x of this.items) { x.active = x.id === id; if (x.active) found = true; }
    return found;
  }
  async getActiveKey() { return (this.items.find((x) => x.active) || this.items[0])?.secret || null; }
  async getKeyById(id) { return this.items.find((x) => x.id === id)?.secret || null; }
}

test('Token optimizer: bağlam kırpma ve kod sıkıştırma ölçülebilir tasarruf sağlar', () => {
  const longCode = '```kotlin\n' + 'val x = 1\n'.repeat(120) + '```';
  const rawMessages = [
    { role: 'user', content: 'MainActivity.kt dosyasını incele.\n' + longCode },
    { role: 'assistant', content: 'İncelendi, şu değişiklikler öneriliyor:\n' + longCode },
    { role: 'user', content: 'Şimdi özetle ve sadece 2 madde yaz.' },
    { role: 'assistant', content: '1. WebView havuzunu küçült.\n2. Cache ekle.' },
    { role: 'user', content: 'Son olarak unit test durumunu kontrol et.' },
  ];
  const rawSystem = 'Sen   kıdemli   bir   mimar   asistansın.\n\n\n\nHer zaman kısa ve net yanıt ver.';
  const optSystem = optimizeSystemPrompt(rawSystem, 'MultiClaude Android + CLI');
  const { messages: optMessages } = optimizeContext(rawMessages, {
    contextMode: 'eco',
    contextTokenBudget: 450,
  });

  const metrics = measureOptimization({
    rawSystem,
    rawMessages,
    optimizedSystem: optSystem,
    optimizedMessages: optMessages,
  });

  assert.ok(optMessages.length <= rawMessages.length);
  assert.ok(metrics.optimizedTokens < metrics.baselineTokens);
  assert.ok(metrics.savedPercent > 40, `Beklenen >40% tasarruf, gelen: ${metrics.savedPercent}%`);
});

test('Model yönlendirme: kısa selamlamada Haiku, mimari analizde Opus seçer', () => {
  const cfg = { autoRouteModel: true, model: MODELS.sonnet.id };
  assert.equal(selectModel('merhaba', cfg), MODELS.haiku.id);
  const deepPrompt = 'Mevcut sistemin güvenlik denetimi ve dağıtık mimari tasarımı için kapsamlı bir refactor planı çıkar: ' + 'detay '.repeat(50);
  assert.equal(selectModel(deepPrompt, cfg), MODELS.opus.id);
});

test('KeyManager: anahtar doğrulama, maskeleme ve hata loglarında gizleme', async () => {
  const sec = new MemorySecretStorage();
  const fakeFetch = async () => ({
    ok: true,
    json: async () => ({ model: MODELS.haiku.id, content: [{ type: 'text', text: 'ok' }], usage: { input_tokens: 3, output_tokens: 1 } }),
  });
  const km = new KeyManager(sec, { fetchImpl: fakeFetch });

  await assert.rejects(() => km.addKey('invalid-key'), /sk-ant-/);
  const entry = await km.addKey('sk-ant-api03-secret1234567890abcdef', 'TestKey');
  assert.equal(entry.masked, maskApiKey('sk-ant-api03-secret1234567890abcdef'));
  assert.ok(!entry.masked.includes('secret1234567890'));

  const testRes = await km.testKey(entry.id);
  assert.equal(testRes.ok, true);

  const maskedErr = maskSecret('Hata oluştu: sk-ant-api03-secret1234567890abcdef geçersiz');
  assert.ok(!maskedErr.includes('secret1234567890'));
});

test('ChatService: tekrarlayan isteklerde ResponseCache 0 token ile yanıt döner', async () => {
  const storage = new MemoryStorage();
  const sec = new MemorySecretStorage();
  let apiCalls = 0;
  const fakeFetch = async () => {
    apiCalls += 1;
    return {
      ok: true,
      json: async () => ({
        model: MODELS.haiku.id,
        content: [{ type: 'text', text: 'Merhaba! Hazırım.' }],
        usage: { input_tokens: 18, output_tokens: 6, cache_read_input_tokens: 10 },
      }),
    };
  };

  const configManager = new ConfigManager(storage);
  const statsManager = new StatsManager(storage);
  const keyManager = new KeyManager(sec, { fetchImpl: fakeFetch });
  await keyManager.addKey('sk-ant-api03-testkey1234567890abcdef', 'Mock');

  const chat = new ChatService({ configManager, keyManager, statsManager, storage, fetchImpl: fakeFetch });
  const r1 = await chat.ask({ messages: [{ role: 'user', content: 'merhaba' }], stream: false });
  const r2 = await chat.ask({ messages: [{ role: 'user', content: 'merhaba' }], stream: false });

  assert.equal(apiCalls, 1);
  assert.equal(r1.cacheHit, false);
  assert.equal(r2.cacheHit, true);
  assert.equal(r2.optimization.optimizedTokens, 0);

  const st = await statsManager.load();
  assert.equal(st.requests, 2);
  assert.equal(st.cacheHits, 1);
});

test('AuthManager: PBKDF2 parola doğrulaması ve oturum yönetimi', async () => {
  const storage = new MemoryStorage();
  const auth = new AuthManager(storage);
  assert.equal(await auth.hasAccount(), false);
  await auth.setupPassphrase('dev', 'guclu-parola-123');
  assert.equal(await auth.hasAccount(), true);
  await assert.rejects(() => auth.login('yanlis'), /Parola hatalı/);
  const s = await auth.login('guclu-parola-123');
  assert.equal(s.username, 'dev');
  assert.ok((await auth.getSession()) !== null);
  await auth.logout();
  assert.equal(await auth.getSession(), null);
});

import {
  bumpWindowUsage,
  extractQuotaFriendlyText,
  getWindowUsage,
  pickSmartFreeSlot,
  shouldRotateFreshChat,
} from '../core/free-tier.js';

test('FreeTier: 5 saatlik pencere sayacı ve akıllı slot yönlendirme', () => {
  const now = Date.now();
  const s1 = { id: 1, windowStart: now, windowSent: 0, lastUsed: 0 };
  const s2 = { id: 2, windowStart: now, windowSent: 4, lastUsed: 1 };
  assert.equal(pickSmartFreeSlot([s1, s2], 'merhaba', now).id, 2);
  assert.equal(pickSmartFreeSlot([s1, s2], '```kotlin\n' + 'x'.repeat(400) + '```', now).id, 1);

  bumpWindowUsage(s1, now);
  assert.equal(getWindowUsage(s1, now), 1);
  assert.equal(getWindowUsage(s1, now + 6 * 3600 * 1000), 0);
  assert.equal(shouldRotateFreshChat(6, 6), true);
  assert.equal(shouldRotateFreshChat(5, 6), false);
});

test('FreeTier: kota dostu dosya özetleme hata ve fonksiyon satırlarını korur', () => {
  const bigLog = Array.from({ length: 80 }, (_, i) =>
    i === 35 ? 'ERROR: NullPointerException in MainActivity.kt' : `info line ${i} padding text for size`
  ).join('\n');
  const out = extractQuotaFriendlyText('app.log', bigLog, 600);
  assert.ok(out.length <= 600);
  assert.match(out, /NullPointerException/);
});
