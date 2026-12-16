const SESSION_KEY = 'multiclaude.session.v1';
const USER_KEY = 'multiclaude.auth.v1';

async function getWebCrypto() {
  if (globalThis.crypto?.subtle && globalThis.crypto?.getRandomValues) {
    return globalThis.crypto;
  }
  if (typeof process !== 'undefined' && process.versions?.node) {
    const mod = await import('node:crypto');
    return mod.webcrypto;
  }
  throw new Error('WebCrypto desteklenmiyor.');
}

function toHex(buf) {
  return [...new Uint8Array(buf)].map((b) => b.toString(16).padStart(2, '0')).join('');
}

function fromHex(hex) {
  const out = new Uint8Array(hex.length / 2);
  for (let i = 0; i < out.length; i++) {
    out[i] = parseInt(hex.slice(i * 2, i * 2 + 2), 16);
  }
  return out;
}

export async function derivePasswordHash(password, saltHex = null) {
  const wc = await getWebCrypto();
  const subtle = wc.subtle;
  const salt = saltHex ? fromHex(saltHex) : wc.getRandomValues(new Uint8Array(16));
  const keyMaterial = await subtle.importKey(
    'raw',
    new TextEncoder().encode(String(password)),
    'PBKDF2',
    false,
    ['deriveBits']
  );
  const bits = await subtle.deriveBits(
    { name: 'PBKDF2', salt, iterations: 100_000, hash: 'SHA-256' },
    keyMaterial,
    256
  );
  return { salt: toHex(salt), hash: toHex(bits) };
}

export class AuthManager {
  constructor(storage, sessionStore = storage) {
    this.storage = storage;
    this.sessionStore = sessionStore;
  }

  async hasAccount() {
    return Boolean(await this.storage.getItem(USER_KEY));
  }

  async setupPassphrase(username, passphrase) {
    if (!passphrase || String(passphrase).length < 4) {
      throw new Error('Parola en az 4 karakter olmalıdır.');
    }
    const { salt, hash } = await derivePasswordHash(passphrase);
    const record = {
      username: String(username || 'kullanici').trim() || 'kullanici',
      salt,
      hash,
      createdAt: new Date().toISOString(),
    };
    await this.storage.setItem(USER_KEY, JSON.stringify(record));
    return this.createSession(record.username);
  }

  async login(passphrase, timeoutMin = 60) {
    const raw = await this.storage.getItem(USER_KEY);
    if (!raw) throw new Error('Henüz yerel hesap oluşturulmamış.');
    const record = typeof raw === 'string' ? JSON.parse(raw) : raw;
    const { hash } = await derivePasswordHash(passphrase, record.salt);
    if (hash !== record.hash) {
      throw new Error('Parola hatalı.');
    }
    return this.createSession(record.username, timeoutMin);
  }

  async createSession(username, timeoutMin = 60) {
    const wc = await getWebCrypto();
    const tokenBytes = wc.getRandomValues(new Uint8Array(24));
    const session = {
      username,
      token: toHex(tokenBytes),
      expiresAt: Date.now() + Math.max(5, timeoutMin) * 60_000,
    };
    await this.sessionStore.setItem(SESSION_KEY, JSON.stringify(session));
    return session;
  }

  async getSession() {
    const raw = await this.sessionStore.getItem(SESSION_KEY);
    if (!raw) return null;
    try {
      const s = typeof raw === 'string' ? JSON.parse(raw) : raw;
      if (!s.expiresAt || Date.now() > s.expiresAt) {
        await this.logout();
        return null;
      }
      return s;
    } catch {
      return null;
    }
  }

  async logout() {
    await this.sessionStore.removeItem(SESSION_KEY);
  }
}
