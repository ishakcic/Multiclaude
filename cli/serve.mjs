import http from 'node:http';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { NodeFileStorage } from './storage-node.mjs';
import { ConfigManager } from '../core/config.js';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const ROOT = path.resolve(__dirname, '..');
const ASSETS_DIR = path.join(ROOT, 'app', 'src', 'main', 'assets');
const CORE_DIR = path.join(ROOT, 'core');

const MIME = {
  '.html': 'text/html; charset=utf-8',
  '.js': 'application/javascript; charset=utf-8',
  '.mjs': 'application/javascript; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.json': 'application/json; charset=utf-8',
  '.svg': 'image/svg+xml',
  '.png': 'image/png',
};

export function startWebServer(port = 4173) {
  const storage = new NodeFileStorage();
  const configManager = new ConfigManager(storage);

  const server = http.createServer(async (req, res) => {
    const urlPath = (req.url || '/').split('?')[0];

    if (urlPath === '/api/config' && req.method === 'GET') {
      const cfg = await configManager.load();
      res.writeHead(200, { 'content-type': 'application/json; charset=utf-8' });
      res.end(JSON.stringify(cfg));
      return;
    }

    if (urlPath === '/api/config' && req.method === 'POST') {
      let body = '';
      req.on('data', (c) => { body += c; });
      req.on('end', async () => {
        try {
          const parsed = JSON.parse(body || '{}');
          const saved = await configManager.save(parsed);
          res.writeHead(200, { 'content-type': 'application/json; charset=utf-8' });
          res.end(JSON.stringify(saved));
        } catch (err) {
          res.writeHead(400, { 'content-type': 'application/json; charset=utf-8' });
          res.end(JSON.stringify({ error: err.message }));
        }
      });
      return;
    }

    let filePath = null;
    if (urlPath === '/' || urlPath === '/index.html' || urlPath === '/assets/index.html') {
      filePath = path.join(ASSETS_DIR, 'index.html');
    } else if (urlPath.startsWith('/assets/core/')) {
      filePath = path.join(CORE_DIR, urlPath.slice('/assets/core/'.length));
    } else if (urlPath.startsWith('/core/')) {
      filePath = path.join(CORE_DIR, urlPath.slice('/core/'.length));
    } else if (urlPath.startsWith('/assets/')) {
      filePath = path.join(ASSETS_DIR, urlPath.slice('/assets/'.length));
    }

    if (!filePath || (!filePath.startsWith(ASSETS_DIR) && !filePath.startsWith(CORE_DIR)) || !fs.existsSync(filePath)) {
      res.writeHead(404, { 'content-type': 'text/plain; charset=utf-8' });
      res.end('Not found');
      return;
    }

    const ext = path.extname(filePath).toLowerCase();
    res.writeHead(200, { 'content-type': MIME[ext] || 'application/octet-stream' });
    fs.createReadStream(filePath).pipe(res);
  });

  return new Promise((resolve) => {
    server.listen(port, '127.0.0.1', () => {
      console.log(`MultiClaude Web arayüzü çalışıyor: http://127.0.0.1:${port}/`);
      resolve(server);
    });
  });
}

if (process.argv[1] && import.meta.url.endsWith('serve.mjs')) {
  startWebServer(Number(process.env.PORT) || 4173);
}
