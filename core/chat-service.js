import { sendClaudeMessage } from './claude-client.js';
import {
  computeMaxTokens,
  hashRequestKey,
  measureOptimization,
  optimizeContext,
  optimizeSystemPrompt,
  ResponseCache,
  selectModel,
} from './token-optimizer.js';

export class ChatService {
  constructor({ configManager, keyManager, statsManager, storage, fetchImpl = globalThis.fetch }) {
    this.configManager = configManager;
    this.keyManager = keyManager;
    this.statsManager = statsManager;
    this.cache = new ResponseCache(storage);
    this.fetchImpl = fetchImpl;
  }

  async ask({
    messages = [],
    systemPrompt = '',
    projectBrief = '',
    model = null,
    maxTokens = null,
    stream = null,
    bypassCache = false,
    onDelta = null,
  }) {
    const cfg = await this.configManager.load();
    const lastUser = [...messages].reverse().find((m) => m.role === 'user');
    const promptText = lastUser ? String(lastUser.content || '') : '';

    const chosenModel = selectModel(promptText, cfg, model);
    const chosenMaxTokens = maxTokens || computeMaxTokens(promptText, cfg);
    const useStream = stream === null ? cfg.stream : Boolean(stream);

    const optSystem = optimizeSystemPrompt(systemPrompt, projectBrief);
    const { messages: optMessages, droppedCount, summarizedCount } = optimizeContext(messages, {
      contextMode: cfg.contextMode,
      contextTokenBudget: cfg.contextTokenBudget,
    });

    const rawSystem = [projectBrief, systemPrompt].filter(Boolean).join('\n');
    const cacheKey = hashRequestKey({
      model: chosenModel,
      system: optSystem,
      messages: optMessages,
    });

    if (!bypassCache && cfg.responseCacheTtlSec > 0) {
      const cached = await this.cache.get(cacheKey, cfg.responseCacheTtlSec);
      if (cached) {
        const metrics = measureOptimization({
          rawSystem,
          rawMessages: messages,
          optimizedSystem: optSystem,
          optimizedMessages: optMessages,
          cacheHit: true,
        });
        await this.statsManager.record({
          model: cached.model || chosenModel,
          usage: { input_tokens: 0, output_tokens: 0 },
          cacheHit: true,
          baselineTokens: metrics.baselineTokens,
          optimizedTokens: 0,
        });
        if (onDelta) onDelta(cached.text, cached.text);
        return {
          text: cached.text,
          model: cached.model || chosenModel,
          usage: { input_tokens: 0, output_tokens: 0 },
          cacheHit: true,
          optimization: { ...metrics, droppedCount, summarizedCount },
        };
      }
    }

    const apiKey = await this.keyManager.getActiveKey();
    if (!apiKey) {
      throw new Error('Aktif Claude API anahtarı bulunamadı. Ayarlar veya `api-key add` ile ekleyin.');
    }

    const res = await sendClaudeMessage({
      apiKey,
      model: chosenModel,
      system: optSystem,
      messages: optMessages,
      maxTokens: chosenMaxTokens,
      stopSequences: cfg.stopSequences,
      stream: useStream,
      promptCaching: cfg.promptCaching,
      onDelta,
      fetchImpl: this.fetchImpl,
    });

    const metrics = measureOptimization({
      rawSystem,
      rawMessages: messages,
      optimizedSystem: optSystem,
      optimizedMessages: optMessages,
      cacheHit: false,
    });

    await this.statsManager.record({
      model: res.model || chosenModel,
      usage: res.usage,
      cacheHit: false,
      baselineTokens: metrics.baselineTokens,
      optimizedTokens: res.usage?.input_tokens || metrics.optimizedTokens,
    });

    if (cfg.responseCacheTtlSec > 0 && res.text) {
      await this.cache.set(
        cacheKey,
        { text: res.text, model: res.model || chosenModel },
        cfg.responseCacheMaxEntries
      );
    }

    return {
      text: res.text,
      model: res.model || chosenModel,
      usage: res.usage || {},
      stopReason: res.stopReason || null,
      cacheHit: false,
      optimization: { ...metrics, droppedCount, summarizedCount },
    };
  }
}
