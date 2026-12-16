export const FIVE_HOURS_MS = 5 * 60 * 60 * 1000;

export function getWindowUsage(slot, now = Date.now(), windowMs = FIVE_HOURS_MS) {
  if (!slot) return 0;
  const start = Number(slot.windowStart) || 0;
  if (!start || now - start > windowMs) return 0;
  return Number(slot.windowSent) || 0;
}

export function bumpWindowUsage(slot, now = Date.now(), windowMs = FIVE_HOURS_MS) {
  if (!slot) return slot;
  const start = Number(slot.windowStart) || 0;
  if (!start || now - start > windowMs) {
    slot.windowStart = now;
    slot.windowSent = 1;
  } else {
    slot.windowSent = (Number(slot.windowSent) || 0) + 1;
  }
  return slot;
}

export function estimateRemainingQuota(slot, now = Date.now(), maxPerWindow = 12) {
  const used = getWindowUsage(slot, now);
  return Math.max(0, maxPerWindow - used);
}

export function isHeavyPrompt(promptText = '') {
  const s = String(promptText || '');
  return s.length > 350 || s.includes('```') || (s.match(/\n/g) || []).length >= 6;
}

/**
 * Ağır/kod isteklerini en taze (en az kullanılmış) ücretsiz hesaba,
 * kısa/hafif istekleri ise halihazırda kullanılmış ama limiti dolmamış hesaba yönlendirir.
 */
export function pickSmartFreeSlot(pool = [], promptText = '', now = Date.now(), maxPerWindow = 12) {
  if (!pool.length) return null;
  const heavy = isHeavyPrompt(promptText);
  const scored = pool.map((s) => ({
    slot: s,
    used: getWindowUsage(s, now),
  }));

  if (heavy) {
    scored.sort((a, b) => a.used - b.used || (a.slot.lastUsed || 0) - (b.slot.lastUsed || 0));
    return scored[0].slot;
  }

  // Hafif istek: tamamen taze (0) hesapları ağır işlere saklamak için
  // önce 1..(maxPerWindow-2) aralığındaki slotları tercih et
  const partiallyUsed = scored.filter((x) => x.used > 0 && x.used < maxPerWindow - 1);
  if (partiallyUsed.length) {
    partiallyUsed.sort((a, b) => b.used - a.used);
    return partiallyUsed[0].slot;
  }
  scored.sort((a, b) => a.used - b.used || (a.slot.lastUsed || 0) - (b.slot.lastUsed || 0));
  return scored[0].slot;
}

export function shouldRotateFreshChat(turnsInSlot = 0, maxTurns = 6) {
  return Number(turnsInSlot) >= Number(maxTurns);
}

/**
 * Dosya yükleme kotasını harcamamak için kod/log dosyalarından
 * yalnızca hata satırları, fonksiyon imzaları ve baş/son satırları çıkarır.
 */
export function extractQuotaFriendlyText(filename = 'dosya.txt', content = '', maxChars = 1200) {
  const lines = String(content || '').replace(/\r\n/g, '\n').split('\n');
  if (lines.join('\n').length <= maxChars) {
    return `[KOTA DOSTU DOSYA: ${filename}]\n${lines.join('\n').trim()}`;
  }

  const picked = [];
  const seen = new Set();
  const addLine = (idx, line) => {
    const t = line.trimEnd();
    if (!t || seen.has(idx)) return;
    seen.add(idx);
    picked.push(`${idx + 1}: ${t}`);
  };

  // İlk 8 satır
  for (let i = 0; i < Math.min(8, lines.length); i++) addLine(i, lines[i]);

  // Hata / uyarı / fonksiyon / sınıf imzaları
  const sigRe = /(error|exception|fatal|warn|fail|traceback|caused by|^\s*(export\s+)?(async\s+)?(function|class|def|fun|object|interface|const\s+\w+\s*=))/i;
  for (let i = 0; i < lines.length; i++) {
    if (sigRe.test(lines[i])) addLine(i, lines[i]);
    if (picked.join('\n').length > maxChars - 220) break;
  }

  // Son 6 satır
  for (let i = Math.max(0, lines.length - 6); i < lines.length; i++) addLine(i, lines[i]);

  let out = `[KOTA DOSTU ÖZET: ${filename} (${lines.length} satır)]\n` + picked.join('\n');
  if (out.length > maxChars) out = out.slice(0, maxChars - 1) + '…';
  return out;
}
