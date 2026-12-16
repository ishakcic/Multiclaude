import { MODELS, resolveModelId } from './constants.js';

export function estimateTokens(text) {
  if (!text) return 0;
  const str = typeof text === 'string' ? text : JSON.stringify(text);
  // Kod ve noktalama yoğun metinlerde ~3.4 karakter/token, düz metinde ~4
  const codeSignals = (str.match(/[{}()[\];=<>`]/g) || []).length;
  const ratio = codeSignals > str.length * 0.04 ? 3.3 : 3.8;
  return Math.max(1, Math.ceil(str.length / ratio));
}

export function estimateMessagesTokens(messages = [], system = '') {
  let total = estimateTokens(system);
  for (const m of messages) {
    const content = typeof m.content === 'string' ? m.content : JSON.stringify(m.content || '');
    total += estimateTokens(content) + 4;
  }
  return total;
}

export function compactCodeText(text, isRecent = false, maxChars = 220) {
  if (!text) return '';
  const cleaned = String(text).replace(/\r\n/g, '\n').replace(/\n{3,}/g, '\n\n').trim();
  if (isRecent && cleaned.length <= maxChars) return cleaned;

  const files = [...new Set(
    cleaned.match(/[A-Za-z0-9_.-]+\.(kt|java|html|js|mjs|ts|py|json|xml|css|md|sh)\b/gi) || []
  )].slice(0, 5);

  let pruned = cleaned.replace(/```([a-zA-Z0-9_-]*)\n([\s\S]*?)```/g, (_, lang, code) => {
    const lines = code.split('\n').length;
    return `[${lang || 'kod'}:${lines}s]`;
  });
  pruned = pruned.replace(/[ \t]+/g, ' ').replace(/\n+/g, ' ').trim();
  if (pruned.length > maxChars) pruned = pruned.slice(0, maxChars) + '…';
  return files.length ? `${pruned} [${files.join(',')}]` : pruned;
}

export function optimizeSystemPrompt(systemPrompt = '', projectBrief = '') {
  const parts = [];
  if (projectBrief && projectBrief.trim()) {
    parts.push(`Proje: ${projectBrief.trim().replace(/\s+/g, ' ').slice(0, 500)}`);
  }
  if (systemPrompt && systemPrompt.trim()) {
    parts.push(
      systemPrompt
        .trim()
        .replace(/[ \t]+/g, ' ')
        .replace(/\n{3,}/g, '\n\n')
    );
  }
  return parts.join('\n');
}

export function selectModel(prompt, config, explicitModel = null) {
  if (explicitModel) return resolveModelId(explicitModel);
  if (!config?.autoRouteModel) return resolveModelId(config?.model);

  const text = String(prompt || '').trim();
  const tok = estimateTokens(text);
  const lower = text.toLowerCase();

  const deepHints = /(mimari|tasarla|refactor|güvenlik denetimi|derinlemesine|architecture|audit|proof|karmaşık)/i;
  if (deepHints.test(lower) && tok > 60) {
    return MODELS.opus.id;
  }

  const fastHints = /^(merhaba|selam|hi|hello|test|nedir|özetle|çevir|listele|kaç)\b/i;
  if (tok <= 45 || (tok <= 90 && fastHints.test(lower) && !text.includes('```'))) {
    return MODELS.haiku.id;
  }

  return resolveModelId(config?.model || MODELS.sonnet.id);
}

export function computeMaxTokens(prompt, config) {
  const configured = Number(config?.maxTokens) || 1536;
  const tok = estimateTokens(prompt);
  if (tok <= 25 && !/kod|yaz|örnek|detay|rapor|plan/i.test(String(prompt || ''))) {
    return Math.min(configured, 512);
  }
  return configured;
}

export function optimizeContext(messages = [], options = {}) {
  const mode = options.contextMode || 'eco';
  const tokenBudget = Number(options.contextTokenBudget) || 900;
  const normalized = messages
    .filter((m) => m && (m.role === 'user' || m.role === 'assistant') && String(m.content || '').trim())
    .map((m) => ({
      role: m.role,
      content: String(m.content).replace(/\r\n/g, '\n').trim(),
    }));

  if (normalized.length <= 1 || mode === 'zero') {
    const lastUser = normalized.slice(-1);
    return {
      messages: lastUser,
      droppedCount: Math.max(0, normalized.length - lastUser.length),
      summarizedCount: 0,
    };
  }

  if (mode === 'full') {
    return { messages: normalized, droppedCount: 0, summarizedCount: 0 };
  }

  const latest = normalized[normalized.length - 1];
  const history = normalized.slice(0, -1);
  const keepRecentCount = mode === 'smart' ? 4 : 2;
  const recent = history.slice(-keepRecentCount);
  const older = history.slice(0, Math.max(0, history.length - keepRecentCount));

  let remainingBudget = Math.max(120, tokenBudget - estimateTokens(latest.content));
  const selectedRecent = [];

  for (let i = recent.length - 1; i >= 0; i--) {
    const m = recent[i];
    const maxChars = mode === 'smart' ? 900 : 450;
    const text = m.content.length > maxChars ? compactCodeText(m.content, true, maxChars) : m.content;
    const cost = estimateTokens(text);
    if (cost <= remainingBudget || selectedRecent.length === 0) {
      selectedRecent.unshift({ role: m.role, content: text });
      remainingBudget -= cost;
    }
  }

  let summarizedCount = 0;
  const out = [];
  if (older.length > 0 && remainingBudget > 60) {
    const bullets = [];
    for (const m of older.slice(-6)) {
      const line = `${m.role === 'user' ? 'U' : 'A'}: ${compactCodeText(m.content, false, 120)}`;
      const c = estimateTokens(line);
      if (c <= remainingBudget) {
        bullets.push(line);
        remainingBudget -= c;
        summarizedCount += 1;
      }
    }
    if (bullets.length > 0) {
      out.push({
        role: 'user',
        content: `[Özet Bağlam]\n${bullets.join('\n')}`,
      });
      out.push({
        role: 'assistant',
        content: 'Anlaşıldı, bağlamı koruyarak devam ediyorum.',
      });
    }
  }

  // Anthropic API ardışık aynı rolü kabul etmez; ardışık rolleri birleştir
  const merged = [...out, ...selectedRecent, latest];
  const finalMessages = [];
  for (const msg of merged) {
    const prev = finalMessages[finalMessages.length - 1];
    if (prev && prev.role === msg.role) {
      prev.content = `${prev.content}\n\n${msg.content}`;
    } else {
      finalMessages.push({ ...msg });
    }
  }

  // İlk mesaj her zaman 'user' olmalı
  while (finalMessages.length > 1 && finalMessages[0].role !== 'user') {
    finalMessages.shift();
  }

  return {
    messages: finalMessages,
    droppedCount: Math.max(0, older.length - summarizedCount),
    summarizedCount,
  };
}

export function hashRequestKey({ model, system, messages }) {
  const payload = JSON.stringify({
    m: model,
    s: String(system || '').trim().toLowerCase(),
    msgs: (messages || []).map((x) => `${x.role}:${String(x.content || '').trim()}`),
  });
  // FNV-1a 64-bit benzeri çift 32-bit hash (Node ve Tarayıcıda senkron çalışır)
  let h1 = 0x811c9dc5;
  let h2 = 0x811c9dc5;
  for (let i = 0; i < payload.length; i++) {
    const ch = payload.charCodeAt(i);
    h1 ^= ch;
    h1 = Math.imul(h1, 0x01000193);
    h2 ^= ch ^ (i & 0xff);
    h2 = Math.imul(h2, 0x01000193);
  }
  return `mc_${(h1 >>> 0).toString(16)}_${(h2 >>> 0).toString(16)}`;
}

export class ResponseCache {
  constructor(storage) {
    this.storage = storage;
    this.key = 'multiclaude.cache.v1';
  }

  async _loadMap() {
    const raw = await this.storage.getItem(this.key);
    if (!raw) return {};
    try {
      return typeof raw === 'string' ? JSON.parse(raw) : raw;
    } catch {
      return {};
    }
  }

  async _saveMap(map) {
    await this.storage.setItem(this.key, JSON.stringify(map));
  }

  async get(cacheKey, ttlSec = 600) {
    if (!ttlSec || ttlSec <= 0) return null;
    const map = await this._loadMap();
    const entry = map[cacheKey];
    if (!entry) return null;
    if (Date.now() - entry.at > ttlSec * 1000) {
      delete map[cacheKey];
      await this._saveMap(map);
      return null;
    }
    return entry;
  }

  async set(cacheKey, value, maxEntries = 100) {
    const map = await this._loadMap();
    map[cacheKey] = { ...value, at: Date.now() };
    const keys = Object.keys(map);
    if (keys.length > maxEntries) {
      keys.sort((a, b) => (map[a].at || 0) - (map[b].at || 0));
      for (const k of keys.slice(0, keys.length - maxEntries)) {
        delete map[k];
      }
    }
    await this._saveMap(map);
  }

  async clear() {
    await this.storage.removeItem(this.key);
  }

  async info() {
    const map = await this._loadMap();
    return { entries: Object.keys(map).length };
  }
}

export function measureOptimization({
  rawSystem = '',
  rawMessages = [],
  optimizedSystem = '',
  optimizedMessages = [],
  cacheHit = false,
}) {
  const baselineTokens = estimateMessagesTokens(rawMessages, rawSystem);
  const optimizedTokens = cacheHit ? 0 : estimateMessagesTokens(optimizedMessages, optimizedSystem);
  const savedTokens = Math.max(0, baselineTokens - optimizedTokens);
  const savedPercent = baselineTokens > 0 ? Math.round((savedTokens / baselineTokens) * 1000) / 10 : 0;
  return { baselineTokens, optimizedTokens, savedTokens, savedPercent };
}
