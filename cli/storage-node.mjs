import fs from 'node:fs';
import path from 'node:path';
import os from 'node:os';
import crypto from 'node:crypto';
import { execFileSync } from 'node:child_process';

export function resolveConfigDir(customDir = null) {
  if (customDir) return customDir;
  if (process.env.MULTICLAUDE_HOME) return process.env.MULTICLAUDE_HOME;
  if (process.platform === 'win32' && process.env.APPDATA) {
    return path.join(process.env.APPDATA, 'multiclaude');
  }
  return path.join(os.homedir(), '.config', 'multiclaude');
}

function ensureSecureDir(dir) {
  fs.mkdirSync(dir, { recursive: true, mode: 0o700 });
  try {
    fs.chmodSync(dir, 0o700);
  } catch {
    // Windows'ta chmod kısıtlı olabilir
  }
}

export class NodeFileStorage {
  constructor(baseDir = null) {
    this.dir = resolveConfigDir(baseDir);
    ensureSecureDir(this.dir);
    this.fileMap = {
      'multiclaude.config.v1': 'config.json',
      'multiclaude.stats.v1': 'stats.json',
      'multiclaude.cache.v1': 'cache.json',
      'multiclaude.auth.v1': 'auth.json',
      'multiclaude.session.v1': 'session.json',
    };
  }

  _pathFor(key) {
    const safe = this.fileMap[key] || `${key.replace(/[^a-zA-Z0-9._-]/g, '_')}.json`;
    return path.join(this.dir, safe);
  }

  async getItem(key) {
    const p = this._pathFor(key);
    if (!fs.existsSync(p)) return null;
    return fs.readFileSync(p, 'utf8');
  }

  async setItem(key, value) {
    const p = this._pathFor(key);
    fs.writeFileSync(p, String(value), { encoding: 'utf8', mode: 0o600 });
    try {
      fs.chmodSync(p, 0o600);
    } catch {
      // ignore
    }
  }

  async removeItem(key) {
    const p = this._pathFor(key);
    if (fs.existsSync(p)) fs.unlinkSync(p);
  }
}

function tryOsKeychainSet(service, account, secret) {
  try {
    if (process.platform === 'darwin') {
      execFileSync('security', ['add-generic-password', '-U', '-a', account, '-s', service, '-w', secret], {
        stdio: 'ignore',
      });
      return true;
    }
    if (process.platform === 'linux') {
      execFileSync('secret-tool', ['store', '--label=MultiClaude API Key', 'service', service, 'account', account], {
        input: secret,
        stdio: ['pipe', 'ignore', 'ignore'],
      });
      return true;
    }
  } catch {
    return false;
  }
  return false;
}

function tryOsKeychainGet(service, account) {
  try {
    if (process.platform === 'darwin') {
      return execFileSync('security', ['find-generic-password', '-a', account, '-s', service, '-w'], {
        encoding: 'utf8',
        stdio: ['ignore', 'pipe', 'ignore'],
      }).trim();
    }
    if (process.platform === 'linux') {
      return execFileSync('secret-tool', ['lookup', 'service', service, 'account', account], {
        encoding: 'utf8',
        stdio: ['ignore', 'pipe', 'ignore'],
      }).trim();
    }
  } catch {
    return null;
  }
  return null;
}

function tryOsKeychainDelete(service, account) {
  try {
    if (process.platform === 'darwin') {
      execFileSync('security', ['delete-generic-password', '-a', account, '-s', service], { stdio: 'ignore' });
      return true;
    }
    if (process.platform === 'linux') {
      execFileSync('secret-tool', ['clear', 'service', service, 'account', account], { stdio: 'ignore' });
      return true;
    }
  } catch {
    return false;
  }
  return false;
}

export class NodeSecretStorage {
  constructor(baseDir = null) {
    this.dir = resolveConfigDir(baseDir);
    ensureSecureDir(this.dir);
    this.metaPath = path.join(this.dir, 'keys.meta.json');
    this.vaultPath = path.join(this.dir, 'credentials.enc');
    this.service = 'com.multiclaude.cli';
  }

  _deriveKey() {
    const seed = `${os.hostname()}|${os.userInfo().username}|${process.env.MULTICLAUDE_VAULT_PASS || 'mc-local-vault'}`;
    return crypto.scryptSync(seed, 'multiclaude-salt-v1', 32);
  }

  _readEncryptedVault() {
    if (!fs.existsSync(this.vaultPath)) return {};
    try {
      const pkg = JSON.parse(fs.readFileSync(this.vaultPath, 'utf8'));
      const decipher = crypto.createDecipheriv(
        'aes-256-gcm',
        this._deriveKey(),
        Buffer.from(pkg.iv, 'hex')
      );
      decipher.setAuthTag(Buffer.from(pkg.tag, 'hex'));
      const plain = Buffer.concat([
        decipher.update(Buffer.from(pkg.ct, 'hex')),
        decipher.final(),
      ]).toString('utf8');
      return JSON.parse(plain);
    } catch {
      return {};
    }
  }

  _writeEncryptedVault(obj) {
    const iv = crypto.randomBytes(12);
    const cipher = crypto.createCipheriv('aes-256-gcm', this._deriveKey(), iv);
    const ct = Buffer.concat([cipher.update(JSON.stringify(obj), 'utf8'), cipher.final()]);
    const tag = cipher.getAuthTag();
    fs.writeFileSync(
      this.vaultPath,
      JSON.stringify({ iv: iv.toString('hex'), tag: tag.toString('hex'), ct: ct.toString('hex') }),
      { encoding: 'utf8', mode: 0o600 }
    );
    try {
      fs.chmodSync(this.vaultPath, 0o600);
    } catch {
      // ignore
    }
  }

  _readMeta() {
    if (!fs.existsSync(this.metaPath)) return [];
    try {
      return JSON.parse(fs.readFileSync(this.metaPath, 'utf8'));
    } catch {
      return [];
    }
  }

  _writeMeta(list) {
    fs.writeFileSync(this.metaPath, JSON.stringify(list, null, 2), { encoding: 'utf8', mode: 0o600 });
    try {
      fs.chmodSync(this.metaPath, 0o600);
    } catch {
      // ignore
    }
  }

  async saveKey(entry, rawKey) {
    const list = this._readMeta().map((k) => ({ ...k, active: false }));
    const usedKeychain = tryOsKeychainSet(this.service, entry.id, rawKey);
    if (!usedKeychain) {
      const vault = this._readEncryptedVault();
      vault[entry.id] = rawKey;
      this._writeEncryptedVault(vault);
    }
    list.push({ ...entry, active: true, backend: usedKeychain ? 'os-keychain' : 'aes-256-gcm-0600' });
    this._writeMeta(list);
  }

  async listKeys() {
    return this._readMeta();
  }

  async removeKey(id) {
    const list = this._readMeta();
    const next = list.filter((k) => k.id !== id);
    if (next.length && !next.some((k) => k.active)) next[0].active = true;
    this._writeMeta(next);
    tryOsKeychainDelete(this.service, id);
    const vault = this._readEncryptedVault();
    if (id in vault) {
      delete vault[id];
      this._writeEncryptedVault(vault);
    }
    return next.length !== list.length;
  }

  async setActiveKey(id) {
    const list = this._readMeta();
    let found = false;
    for (const k of list) {
      k.active = k.id === id;
      if (k.active) found = true;
    }
    if (found) this._writeMeta(list);
    return found;
  }

  async getKeyById(id) {
    const fromKeychain = tryOsKeychainGet(this.service, id);
    if (fromKeychain) return fromKeychain;
    const vault = this._readEncryptedVault();
    return vault[id] || null;
  }

  async getActiveKey() {
    const list = this._readMeta();
    const act = list.find((k) => k.active) || list[0];
    if (!act) return null;
    return this.getKeyById(act.id);
  }
}
