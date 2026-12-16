import { MODELS } from './constants.js';
import { maskSecret, sendClaudeMessage } from './claude-client.js';

export function maskApiKey(key) {
  const s = String(key || '').trim();
  if (!s) return '';
  if (s.length <= 12) return '••••' + s.slice(-4);
  return `${s.slice(0, 10)}••••${s.slice(-4)}`;
}

export function validateApiKeyFormat(key) {
  const s = String(key || '').trim();
  if (!s) return { valid: false, reason: 'API anahtarı boş olamaz.' };
  if (!s.startsWith('sk-ant-')) {
    return { valid: false, reason: 'Geçersiz format: Claude API anahtarı "sk-ant-" ile başlamalıdır.' };
  }
  if (s.length < 24) {
    return { valid: false, reason: 'API anahtarı çok kısa görünüyor.' };
  }
  return { valid: true };
}

export class KeyManager {
  constructor(secretStorage, { fetchImpl = globalThis.fetch } = {}) {
    this.secretStorage = secretStorage;
    this.fetchImpl = fetchImpl;
  }

  async addKey(rawKey, label = 'Varsayılan') {
    const key = String(rawKey || '').trim();
    const check = validateApiKeyFormat(key);
    if (!check.valid) throw new Error(check.reason);

    const id = `k_${Date.now().toString(36)}`;
    const entry = {
      id,
      label: String(label || 'Varsayılan').trim().slice(0, 40),
      masked: maskApiKey(key),
      createdAt: new Date().toISOString(),
    };
    await this.secretStorage.saveKey(entry, key);
    return entry;
  }

  async listKeys() {
    const items = await this.secretStorage.listKeys();
    return items.map((k) => ({
      id: k.id,
      label: k.label,
      masked: k.masked,
      active: Boolean(k.active),
      createdAt: k.createdAt || null,
    }));
  }

  async removeKey(id) {
    return this.secretStorage.removeKey(id);
  }

  async setActiveKey(id) {
    return this.secretStorage.setActiveKey(id);
  }

  async getActiveKey() {
    return this.secretStorage.getActiveKey();
  }

  async testKey(rawKeyOrId = null) {
    let keyToTest = null;
    if (rawKeyOrId && String(rawKeyOrId).startsWith('sk-ant-')) {
      keyToTest = String(rawKeyOrId).trim();
    } else if (rawKeyOrId) {
      keyToTest = await this.secretStorage.getKeyById(rawKeyOrId);
    } else {
      keyToTest = await this.secretStorage.getActiveKey();
    }

    if (!keyToTest) {
      return { ok: false, error: 'Test edilecek API anahtarı bulunamadı.' };
    }

    const t0 = Date.now();
    try {
      const res = await sendClaudeMessage({
        apiKey: keyToTest,
        model: MODELS.haiku.id,
        messages: [{ role: 'user', content: 'ping' }],
        maxTokens: 1,
        stream: false,
        promptCaching: false,
        fetchImpl: this.fetchImpl,
      });
      return {
        ok: true,
        latencyMs: Date.now() - t0,
        model: res.model,
        masked: maskApiKey(keyToTest),
      };
    } catch (err) {
      return {
        ok: false,
        latencyMs: Date.now() - t0,
        error: maskSecret(err?.message || 'Doğrulama başarısız'),
      };
    }
  }
}
