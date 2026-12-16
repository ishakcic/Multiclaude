import {
  ANTHROPIC_API_URL,
  ANTHROPIC_VERSION,
  PROMPT_CACHING_BETA,
} from './constants.js';

export function maskSecret(input) {
  if (!input) return '';
  return String(input).replace(/sk-ant-[A-Za-z0-9_-]{6,}/g, (m) => {
    return `${m.slice(0, 10)}••••${m.slice(-4)}`;
  });
}

export function buildAnthropicPayload({
  model,
  system = '',
  messages = [],
  maxTokens = 1536,
  stopSequences = [],
  stream = false,
  promptCaching = true,
}) {
  const payload = {
    model,
    max_tokens: maxTokens,
    messages,
    stream: Boolean(stream),
  };

  if (stopSequences && stopSequences.length > 0) {
    payload.stop_sequences = stopSequences;
  }

  if (system && system.trim()) {
    payload.system = promptCaching
      ? [{ type: 'text', text: system.trim(), cache_control: { type: 'ephemeral' } }]
      : system.trim();
  }

  return payload;
}

export async function sendClaudeMessage({
  apiKey,
  model,
  system = '',
  messages = [],
  maxTokens = 1536,
  stopSequences = [],
  stream = false,
  promptCaching = true,
  onDelta = null,
  fetchImpl = globalThis.fetch,
}) {
  if (!apiKey) {
    throw new Error('Claude API anahtarı bulunamadı. Önce API anahtarı ekleyin.');
  }
  if (!fetchImpl) {
    throw new Error('Bu ortamda fetch API desteklenmiyor.');
  }

  const headers = {
    'content-type': 'application/json',
    'x-api-key': apiKey,
    'anthropic-version': ANTHROPIC_VERSION,
    'anthropic-dangerous-direct-browser-access': 'true',
  };
  if (promptCaching && system && system.trim()) {
    headers['anthropic-beta'] = PROMPT_CACHING_BETA;
  }

  const payload = buildAnthropicPayload({
    model,
    system,
    messages,
    maxTokens,
    stopSequences,
    stream,
    promptCaching,
  });

  const res = await fetchImpl(ANTHROPIC_API_URL, {
    method: 'POST',
    headers,
    body: JSON.stringify(payload),
  });

  if (!res.ok) {
    let errText = '';
    try {
      errText = await res.text();
    } catch {
      errText = `HTTP ${res.status}`;
    }
    throw new Error(maskSecret(`Claude API hatası (${res.status}): ${errText.slice(0, 300)}`));
  }

  if (!stream) {
    const data = await res.json();
    const text = (data.content || [])
      .filter((b) => b.type === 'text')
      .map((b) => b.text)
      .join('');
    return {
      text,
      model: data.model || model,
      usage: data.usage || {},
      stopReason: data.stop_reason || null,
    };
  }

  // SSE Streaming parser (Web & Node ReadableStream uyumlu)
  const reader = res.body.getReader();
  const decoder = new TextDecoder('utf-8');
  let buffer = '';
  let fullText = '';
  let resolvedModel = model;
  let stopReason = null;
  const usage = {
    input_tokens: 0,
    output_tokens: 0,
    cache_creation_input_tokens: 0,
    cache_read_input_tokens: 0,
  };

  while (true) {
    const { value, done } = await reader.read();
    if (done) break;
    buffer += decoder.decode(value, { stream: true });
    const lines = buffer.split('\n');
    buffer = lines.pop() || '';

    for (const rawLine of lines) {
      const line = rawLine.trim();
      if (!line.startsWith('data:')) continue;
      const jsonStr = line.slice(5).trim();
      if (!jsonStr || jsonStr === '[DONE]') continue;
      let evt;
      try {
        evt = JSON.parse(jsonStr);
      } catch {
        continue;
      }

      if (evt.type === 'message_start' && evt.message) {
        resolvedModel = evt.message.model || resolvedModel;
        if (evt.message.usage) Object.assign(usage, evt.message.usage);
      } else if (evt.type === 'content_block_delta' && evt.delta?.type === 'text_delta') {
        const delta = evt.delta.text || '';
        fullText += delta;
        if (onDelta) onDelta(delta, fullText);
      } else if (evt.type === 'message_delta') {
        if (evt.delta?.stop_reason) stopReason = evt.delta.stop_reason;
        if (evt.usage) Object.assign(usage, evt.usage);
      }
    }
  }

  return { text: fullText, model: resolvedModel, usage, stopReason };
}
