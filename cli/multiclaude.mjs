#!/usr/bin/env node
import readline from 'node:readline';
import { AuthManager } from '../core/auth.js';
import { ChatService } from '../core/chat-service.js';
import { ConfigManager } from '../core/config.js';
import { KeyManager } from '../core/key-manager.js';
import { StatsManager } from '../core/stats.js';
import { maskSecret } from '../core/claude-client.js';
import { NodeFileStorage, NodeSecretStorage, resolveConfigDir } from './storage-node.mjs';
import { startWebServer } from './serve.mjs';

function parseArgs(argv) {
  const positional = [];
  const flags = {};
  for (let i = 0; i < argv.length; i++) {
    const a = argv[i];
    if (a.startsWith('--')) {
      const k = a.slice(2);
      const next = argv[i + 1];
      if (next && !next.startsWith('--')) {
        flags[k] = next;
        i++;
      } else {
        flags[k] = true;
      }
    } else {
      positional.push(a);
    }
  }
  return { positional, flags };
}

async function readSecretPrompt(promptText) {
  if (!process.stdin.isTTY) {
    return new Promise((resolve) => {
      let data = '';
      process.stdin.setEncoding('utf8');
      process.stdin.on('data', (c) => { data += c; });
      process.stdin.on('end', () => resolve(data.trim()));
    });
  }
  return new Promise((resolve) => {
    process.stdout.write(promptText);
    const stdin = process.stdin;
    stdin.setRawMode(true);
    stdin.resume();
    stdin.setEncoding('utf8');
    let value = '';
    const onData = (ch) => {
      if (ch === '\n' || ch === '\r' || ch === '\u0004') {
        stdin.setRawMode(false);
        stdin.pause();
        stdin.removeListener('data', onData);
        process.stdout.write('\n');
        resolve(value.trim());
      } else if (ch === '\u0003') {
        stdin.setRawMode(false);
        process.exit(130);
      } else if (ch === '\u007f' || ch === '\b') {
        if (value.length > 0) {
          value = value.slice(0, -1);
          process.stdout.write('\b \b');
        }
      } else {
        value += ch;
        process.stdout.write('*');
      }
    };
    stdin.on('data', onData);
  });
}

async function readLinePrompt(promptText) {
  const rl = readline.createInterface({ input: process.stdin, output: process.stdout });
  return new Promise((resolve) => {
    rl.question(promptText, (ans) => {
      rl.close();
      resolve(ans.trim());
    });
  });
}

function printHelp() {
  console.log(`MultiClaude CLI — Ortak Core + Token Optimizasyonlu Claude İstemcisi

Kullanım:
  multiclaude <komut> [seçenekler]   (veya: myapp <komut>)

Komutlar:
  login                         Yerel oturum aç veya parola oluştur
  logout                        Aktif oturumu kapat
  chat "<mesaj>"                Claude'a optimize edilmiş istek gönder
    --model <haiku|sonnet|opus> Model seç (varsayılan: otomatik yönlendirme)
    --system "<talimat>"        Sistem talimatı ekle
    --max-tokens <sayı>         Üst yanıt token sınırı
    --no-cache                  Yanıt önbelleğini atla
    --no-stream                 Akış yerine tek parça yanıt al
    --compare                   Önce/sonra token tasarrufu özetini yazdır
  api-key add [--label <ad>]    Gizli girişle Claude API anahtarı ekle
  api-key list                  Kayıtlı anahtarları maskeli listele
  api-key use <id>              Aktif anahtarı değiştir
  api-key remove <id>           Anahtarı sil
  api-key test [id]             Küçük (1 token) test isteğiyle anahtarı doğrula
  stats [--reset]               Token kullanımı ve tasarruf istatistiklerini göster
  config list                   Tüm yapılandırmayı listele
  config get <anahtar>          Tek bir ayarı göster
  config set <anahtar> <değer>  Ayar güncelle (ör. contextMode eco)
  cache info | clear            Yanıt önbelleği durumunu gör / temizle
  web [--port 4173]             Web arayüzünü yerel sunucuda başlat
  help                          Bu yardım ekranını göster

Yapılandırma dizini: ${resolveConfigDir()}`);
}

export async function runCli(argv = process.argv.slice(2)) {
  const { positional, flags } = parseArgs(argv);
  const cmd = positional[0] || 'help';

  const fileStorage = new NodeFileStorage();
  const secretStorage = new NodeSecretStorage();
  const configManager = new ConfigManager(fileStorage);
  const statsManager = new StatsManager(fileStorage);
  const keyManager = new KeyManager(secretStorage);
  const authManager = new AuthManager(fileStorage);
  const chatService = new ChatService({
    configManager,
    keyManager,
    statsManager,
    storage: fileStorage,
  });

  try {
    if (cmd === 'help' || cmd === '--help' || cmd === '-h' || flags.help) {
      printHelp();
      return 0;
    }

    if (cmd === 'login') {
      const hasAcc = await authManager.hasAccount();
      if (!hasAcc) {
        const user = flags.user || (await readLinePrompt('Kullanıcı adı: ')) || 'kullanici';
        const pass = flags.password || (await readSecretPrompt('Yeni parola (en az 4 karakter): '));
        const s = await authManager.setupPassphrase(user, pass);
        console.log(`Hesap oluşturuldu ve oturum açıldı: ${s.username}`);
      } else {
        const pass = flags.password || (await readSecretPrompt('Parola: '));
        const cfg = await configManager.load();
        const s = await authManager.login(pass, cfg.sessionTimeoutMin);
        console.log(`Oturum açıldı: ${s.username} (geçerlilik: ${cfg.sessionTimeoutMin} dk)`);
      }
      return 0;
    }

    if (cmd === 'logout') {
      await authManager.logout();
      console.log('Oturum kapatıldı.');
      return 0;
    }

    if (cmd === 'api-key') {
      const sub = positional[1] || 'list';
      if (sub === 'add') {
        const label = flags.label || 'Varsayılan';
        const raw = flags.key || (await readSecretPrompt('Claude API Anahtarı (gizli giriş): '));
        const added = await keyManager.addKey(raw, label);
        console.log(`Anahtar eklendi: ${added.id} | ${added.label} | ${added.masked}`);
        return 0;
      }
      if (sub === 'list') {
        const keys = await keyManager.listKeys();
        if (!keys.length) {
          console.log('Kayıtlı API anahtarı yok. Eklemek için: multiclaude api-key add');
          return 0;
        }
        for (const k of keys) {
          console.log(`${k.active ? '*' : ' '} ${k.id}\t${k.label}\t${k.masked}`);
        }
        return 0;
      }
      if (sub === 'remove' || sub === 'rm') {
        const id = positional[2];
        if (!id) throw new Error('Kullanım: multiclaude api-key remove <id>');
        const ok = await keyManager.removeKey(id);
        console.log(ok ? `Silindi: ${id}` : `Bulunamadı: ${id}`);
        return ok ? 0 : 1;
      }
      if (sub === 'use') {
        const id = positional[2];
        if (!id) throw new Error('Kullanım: multiclaude api-key use <id>');
        const ok = await keyManager.setActiveKey(id);
        console.log(ok ? `Aktif anahtar: ${id}` : `Bulunamadı: ${id}`);
        return ok ? 0 : 1;
      }
      if (sub === 'test') {
        const id = positional[2] || null;
        const res = await keyManager.testKey(id);
        if (res.ok) {
          console.log(`Doğrulandı (${res.latencyMs} ms) | Model: ${res.model} | Anahtar: ${res.masked}`);
          return 0;
        }
        console.error(`Doğrulama hatası: ${res.error}`);
        return 1;
      }
      throw new Error(`Bilinmeyen api-key alt komutu: ${sub}`);
    }

    if (cmd === 'chat') {
      const prompt = positional.slice(1).join(' ').trim();
      if (!prompt) throw new Error('Kullanım: multiclaude chat "<mesaj>"');

      const streamMode = flags['no-stream'] ? false : undefined;
      let streamed = false;
      const res = await chatService.ask({
        messages: [{ role: 'user', content: prompt }],
        systemPrompt: flags.system || '',
        model: flags.model || null,
        maxTokens: flags['max-tokens'] ? Number(flags['max-tokens']) : null,
        stream: streamMode ?? null,
        bypassCache: Boolean(flags['no-cache']),
        onDelta: (delta) => {
          streamed = true;
          process.stdout.write(delta);
        },
      });
      if (!streamed) {
        process.stdout.write(res.text);
      }
      process.stdout.write('\n');

      if (flags.compare) {
        const opt = res.optimization;
        console.error(
          `[Token] Model=${res.model} | Cache=${res.cacheHit ? 'HIT' : 'MISS'} | ` +
            `Ham≈${opt.baselineTokens} -> Opt=${opt.optimizedTokens} | Tasarruf=${opt.savedTokens} (${opt.savedPercent}%)`
        );
      }
      return 0;
    }

    if (cmd === 'stats') {
      if (flags.reset) {
        await statsManager.reset();
        console.log('Token istatistikleri sıfırlandı.');
        return 0;
      }
      const s = await statsManager.load();
      console.log(`İstek Sayısı       : ${s.requests} (Cache Hit: ${s.cacheHits})`);
      console.log(`Giriş Token        : ${s.inputTokens}`);
      console.log(`Çıkış Token        : ${s.outputTokens}`);
      console.log(`Cache Okuma Token  : ${s.cacheReadTokens}`);
      console.log(`Tahmini Tasarruf   : ${s.savedTokensEstimated} token`);
      return 0;
    }

    if (cmd === 'config') {
      const sub = positional[1] || 'list';
      if (sub === 'list') {
        console.log(JSON.stringify(await configManager.load(), null, 2));
        return 0;
      }
      if (sub === 'get') {
        const k = positional[2];
        const cfg = await configManager.load();
        if (!k) throw new Error('Kullanım: multiclaude config get <anahtar>');
        console.log(JSON.stringify(cfg[k]));
        return 0;
      }
      if (sub === 'set') {
        const k = positional[2];
        const v = positional[3];
        if (!k || v === undefined) throw new Error('Kullanım: multiclaude config set <anahtar> <değer>');
        const updated = await configManager.set(k, v);
        console.log(`${k} = ${JSON.stringify(updated[k])}`);
        return 0;
      }
      throw new Error(`Bilinmeyen config alt komutu: ${sub}`);
    }

    if (cmd === 'cache') {
      const sub = positional[1] || 'info';
      if (sub === 'clear') {
        await chatService.cache.clear();
        console.log('Yanıt önbelleği temizlendi.');
        return 0;
      }
      const info = await chatService.cache.info();
      console.log(`Önbellekteki kayıt sayısı: ${info.entries}`);
      return 0;
    }

    if (cmd === 'web') {
      const port = Number(flags.port) || 4173;
      await startWebServer(port);
      return 0;
    }

    console.error(`Bilinmeyen komut: ${cmd}. Yardım için: multiclaude help`);
    return 1;
  } catch (err) {
    console.error(`Hata: ${maskSecret(err?.message || String(err))}`);
    return 1;
  }
}

const isDirect = process.argv[1] && import.meta.url.endsWith(process.argv[1].replace(/\\/g, '/').split('/').pop());
if (isDirect) {
  runCli().then((code) => process.exit(code));
}
