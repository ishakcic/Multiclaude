import { DEFAULT_CONFIG, resolveModelId } from './constants.js';

export class ConfigManager {
  constructor(storage) {
    this.storage = storage;
    this.key = 'multiclaude.config.v1';
  }

  async load() {
    const raw = await this.storage.getItem(this.key);
    if (!raw) return { ...DEFAULT_CONFIG };
    try {
      const parsed = typeof raw === 'string' ? JSON.parse(raw) : raw;
      return { ...DEFAULT_CONFIG, ...parsed };
    } catch {
      return { ...DEFAULT_CONFIG };
    }
  }

  async save(next) {
    const merged = { ...DEFAULT_CONFIG, ...next };
    merged.model = resolveModelId(merged.model);
    merged.maxTokens = Math.max(1, Math.min(8192, Number(merged.maxTokens) || DEFAULT_CONFIG.maxTokens));
    merged.contextTokenBudget = Math.max(100, Math.min(32000, Number(merged.contextTokenBudget) || DEFAULT_CONFIG.contextTokenBudget));
    merged.responseCacheTtlSec = Math.max(0, Number(merged.responseCacheTtlSec) || 0);
    await this.storage.setItem(this.key, JSON.stringify(merged));
    return merged;
  }

  async set(k, value) {
    const cfg = await this.load();
    if (!(k in DEFAULT_CONFIG)) {
      throw new Error(`Bilinmeyen yapılandırma anahtarı: ${k}`);
    }
    const defVal = DEFAULT_CONFIG[k];
    if (typeof defVal === 'boolean') {
      cfg[k] = value === true || value === 'true' || value === '1';
    } else if (typeof defVal === 'number') {
      const num = Number(value);
      if (Number.isNaN(num)) throw new Error(`Sayısal değer bekleniyor: ${k}`);
      cfg[k] = num;
    } else if (Array.isArray(defVal)) {
      cfg[k] = Array.isArray(value)
        ? value
        : String(value).split(',').map((s) => s.trim()).filter(Boolean);
    } else {
      cfg[k] = String(value);
    }
    return this.save(cfg);
  }
}
