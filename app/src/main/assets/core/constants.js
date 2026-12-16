export const ANTHROPIC_API_URL = 'https://api.anthropic.com/v1/messages';
export const ANTHROPIC_VERSION = '2023-06-01';
export const PROMPT_CACHING_BETA = 'prompt-caching-2024-07-31';

export const MODELS = {
  haiku: {
    id: 'claude-3-5-haiku-latest',
    label: 'Claude 3.5 Haiku (Hızlı / Ekonomik)',
    tier: 'fast',
    defaultMaxTokens: 1024,
  },
  sonnet: {
    id: 'claude-sonnet-4-20250514',
    label: 'Claude Sonnet 4 (Dengeli)',
    tier: 'balanced',
    defaultMaxTokens: 2048,
  },
  opus: {
    id: 'claude-opus-4-20250514',
    label: 'Claude Opus 4 (Derin Analiz)',
    tier: 'deep',
    defaultMaxTokens: 4096,
  },
};

export const DEFAULT_CONFIG = {
  engine: 'hybrid', // 'webview' | 'api' | 'hybrid'
  model: MODELS.sonnet.id,
  autoRouteModel: true,
  maxTokens: 1536,
  stopSequences: ['</done>', '---END---'],
  promptCaching: true,
  responseCacheTtlSec: 600,
  responseCacheMaxEntries: 100,
  contextMode: 'eco', // 'zero' | 'eco' | 'smart' | 'full'
  contextTokenBudget: 900,
  stream: true,
  sessionTimeoutMin: 60,
};

export function resolveModelId(input) {
  if (!input) return DEFAULT_CONFIG.model;
  const key = String(input).trim().toLowerCase();
  if (MODELS[key]) return MODELS[key].id;
  return String(input).trim();
}
