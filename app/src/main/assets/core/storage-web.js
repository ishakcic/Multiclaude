const ENC_VAULT_KEY = 'multiclaude.vault.enc.v1';
const SESSION_VAULT_KEY = 'multiclaude.vault.session.v1';

export class WebStorageAdapter {
  constructor(backing = globalThis.localStorage) {
    this.backing = backing;
  }
  async getItem(k) { return this.backing ? this.backing.getItem(k) : null; }
  async setItem(k, v) { if (this.backing) this.backing.setItem(k, v); }
  async removeItem(k) { if (this.backing) this.backing.removeItem(k); }
}

function bufToB64(buf) {
  const bytes = new Uint8Array(buf);
  let bin = '';
  for (let i = 0; i < bytes.length; i++) bin += String.fromCharCode(bytes[i]);
  return btoa(bin);
}

function b64ToBuf(b64) {
  const bin = atob(b64);
  const out = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
  return out;
}

async function deriveAesKey(passphrase, saltBytes) {
  const subtle = globalThis.crypto.subtle;
  const mat = await subtle.importKey(
    'raw',
    new TextEncoder().encode(passphrase),
    'PBKDF2',
    false,
    ['deriveKey']
  );
  return subtle.deriveKey(
    { name: 'PBKDF2', salt: saltBytes, iterations: 100_000, hash: 'SHA-256' },
    mat,
    { name: 'AES-GCM', length: 256 },
    false,
    ['encrypt', 'decrypt']
  );
}

/**
 * Platforma göre güvenli API anahtarı deposu:
 * 1) APK içindeyse: AndroidBridge (Android Keystore / AES-GCM)
 * 2) Tarayıcıda parola verilmişse: WebCrypto PBKDF2 + AES-GCM (şifreli)
 * 3) Parola yoksa: yalnızca sessionStorage (localStorage ASLA kullanılmaz)
 */
export class WebSecretStorage {
  constructor({ bridge = null, passphrase = '' } = {}) {
    this.bridge = bridge;
    this.passphrase = passphrase;
  }

  setPassphrase(passphrase) {
    this.passphrase = String(passphrase || '');
  }

  getMode() {
    if (this.bridge && typeof this.bridge.vaultSaveKey === 'function') return 'android-keystore';
    if (this.passphrase && globalThis.crypto?.subtle) return 'webcrypto-aes-gcm';
    return 'session-storage';
  }

  async _readVault() {
    if (this.getMode() === 'android-keystore') {
      const raw = this.bridge.vaultListKeys();
      try { return JSON.parse(raw || '[]'); } catch { return []; }
    }
    if (this.getMode() === 'webcrypto-aes-gcm') {
      const encRaw = globalThis.localStorage?.getItem(ENC_VAULT_KEY);
      if (!encRaw) return [];
      const pkg = JSON.parse(encRaw);
      const key = await deriveAesKey(this.passphrase, b64ToBuf(pkg.salt));
      const plain = await globalThis.crypto.subtle.decrypt(
        { name: 'AES-GCM', iv: b64ToBuf(pkg.iv) },
        key,
        b64ToBuf(pkg.ct)
      );
      return JSON.parse(new TextDecoder().decode(plain));
    }
    const raw = globalThis.sessionStorage?.getItem(SESSION_VAULT_KEY);
    try { return raw ? JSON.parse(raw) : []; } catch { return []; }
  }

  async _writeVault(list) {
    if (this.getMode() === 'webcrypto-aes-gcm') {
      const salt = globalThis.crypto.getRandomValues(new Uint8Array(16));
      const iv = globalThis.crypto.getRandomValues(new Uint8Array(12));
      const key = await deriveAesKey(this.passphrase, salt);
      const ct = await globalThis.crypto.subtle.encrypt(
        { name: 'AES-GCM', iv },
        key,
        new TextEncoder().encode(JSON.stringify(list))
      );
      globalThis.localStorage?.setItem(
        ENC_VAULT_KEY,
        JSON.stringify({ salt: bufToB64(salt), iv: bufToB64(iv), ct: bufToB64(ct) })
      );
      return;
    }
    globalThis.sessionStorage?.setItem(SESSION_VAULT_KEY, JSON.stringify(list));
  }

  async saveKey(entry, rawKey) {
    if (this.getMode() === 'android-keystore') {
      this.bridge.vaultSaveKey(entry.id, entry.label, entry.masked, rawKey);
      return;
    }
    const list = await this._readVault();
    for (const item of list) item.active = false;
    list.push({ ...entry, active: true, secret: rawKey });
    await this._writeVault(list);
  }

  async listKeys() {
    const list = await this._readVault();
    return list.map(({ secret, ...meta }) => meta);
  }

  async removeKey(id) {
    if (this.getMode() === 'android-keystore') {
      return Boolean(this.bridge.vaultRemoveKey(id));
    }
    const list = await this._readVault();
    const next = list.filter((k) => k.id !== id);
    if (next.length && !next.some((k) => k.active)) next[0].active = true;
    await this._writeVault(next);
    return next.length !== list.length;
  }

  async setActiveKey(id) {
    if (this.getMode() === 'android-keystore') {
      return Boolean(this.bridge.vaultSetActiveKey(id));
    }
    const list = await this._readVault();
    let found = false;
    for (const item of list) {
      item.active = item.id === id;
      if (item.active) found = true;
    }
    if (found) await this._writeVault(list);
    return found;
  }

  async getActiveKey() {
    if (this.getMode() === 'android-keystore') {
      const k = this.bridge.vaultGetActiveKey();
      return k || null;
    }
    const list = await this._readVault();
    const act = list.find((k) => k.active) || list[0];
    return act?.secret || null;
  }

  async getKeyById(id) {
    if (this.getMode() === 'android-keystore') {
      const k = this.bridge.vaultGetKeyById(id);
      return k || null;
    }
    const list = await this._readVault();
    return list.find((k) => k.id === id)?.secret || null;
  }
}
