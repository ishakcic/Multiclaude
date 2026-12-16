export function emptyStats() {
  return {
    requests: 0,
    cacheHits: 0,
    inputTokens: 0,
    outputTokens: 0,
    cacheCreationTokens: 0,
    cacheReadTokens: 0,
    baselineEstimatedTokens: 0,
    optimizedEstimatedTokens: 0,
    savedTokensEstimated: 0,
    byModel: {},
    updatedAt: null,
  };
}

export class StatsManager {
  constructor(storage) {
    this.storage = storage;
    this.key = 'multiclaude.stats.v1';
  }

  async load() {
    const raw = await this.storage.getItem(this.key);
    if (!raw) return emptyStats();
    try {
      const parsed = typeof raw === 'string' ? JSON.parse(raw) : raw;
      return { ...emptyStats(), ...parsed };
    } catch {
      return emptyStats();
    }
  }

  async record({
    model = 'unknown',
    usage = {},
    cacheHit = false,
    baselineTokens = 0,
    optimizedTokens = 0,
  }) {
    const s = await this.load();
    s.requests += 1;
    if (cacheHit) s.cacheHits += 1;

    const inTok = Number(usage.input_tokens) || 0;
    const outTok = Number(usage.output_tokens) || 0;
    const cacheCreate = Number(usage.cache_creation_input_tokens) || 0;
    const cacheRead = Number(usage.cache_read_input_tokens) || 0;

    s.inputTokens += inTok;
    s.outputTokens += outTok;
    s.cacheCreationTokens += cacheCreate;
    s.cacheReadTokens += cacheRead;

    const base = Math.max(0, Number(baselineTokens) || 0);
    const opt = cacheHit ? 0 : Math.max(0, Number(optimizedTokens) || inTok);
    s.baselineEstimatedTokens += base;
    s.optimizedEstimatedTokens += opt;
    s.savedTokensEstimated += Math.max(0, base - opt) + cacheRead;

    if (!s.byModel[model]) {
      s.byModel[model] = { requests: 0, inputTokens: 0, outputTokens: 0, cacheHits: 0 };
    }
    s.byModel[model].requests += 1;
    s.byModel[model].inputTokens += inTok;
    s.byModel[model].outputTokens += outTok;
    if (cacheHit) s.byModel[model].cacheHits += 1;

    s.updatedAt = new Date().toISOString();
    await this.storage.setItem(this.key, JSON.stringify(s));
    return s;
  }

  async reset() {
    const fresh = emptyStats();
    await this.storage.setItem(this.key, JSON.stringify(fresh));
    return fresh;
  }
}
