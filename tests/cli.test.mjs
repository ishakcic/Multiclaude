import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { execFileSync } from 'node:child_process';

const CLI = path.resolve('cli/multiclaude.mjs');

function runCli(args, env) {
  return execFileSync(process.execPath, [CLI, ...args], {
    encoding: 'utf8',
    env: { ...process.env, ...env },
  });
}

test('CLI entegrasyon: config, api-key add/list/remove, stats ve cache komutları', () => {
  const tmpHome = fs.mkdtempSync(path.join(os.tmpdir(), 'mc-cli-test-'));
  const env = { MULTICLAUDE_HOME: tmpHome };

  const helpOut = runCli(['help'], env);
  assert.match(helpOut, /MultiClaude CLI/);

  const setOut = runCli(['config', 'set', 'contextMode', 'smart'], env);
  assert.match(setOut, /"smart"/);

  const getOut = runCli(['config', 'get', 'contextMode'], env);
  assert.equal(getOut.trim(), '"smart"');

  const addOut = runCli(['api-key', 'add', '--label', 'CI', '--key', 'sk-ant-api03-testkey1234567890abcdef'], env);
  assert.match(addOut, /Anahtar eklendi/);
  assert.ok(!addOut.includes('testkey1234567890abcdef'));

  const listOut = runCli(['api-key', 'list'], env);
  assert.match(listOut, /CI/);
  assert.match(listOut, /sk-ant-api/);
  assert.ok(!listOut.includes('testkey1234567890abcdef'));

  const idMatch = listOut.match(/k_[a-z0-9]+/);
  assert.ok(idMatch, 'Anahtar ID bulunamadı');
  const rmOut = runCli(['api-key', 'remove', idMatch[0]], env);
  assert.match(rmOut, /Silindi/);

  const statsOut = runCli(['stats'], env);
  assert.match(statsOut, /İstek Sayısı/);

  const cacheOut = runCli(['cache', 'clear'], env);
  assert.match(cacheOut, /temizlendi/);

  fs.rmSync(tmpHome, { recursive: true, force: true });
});
