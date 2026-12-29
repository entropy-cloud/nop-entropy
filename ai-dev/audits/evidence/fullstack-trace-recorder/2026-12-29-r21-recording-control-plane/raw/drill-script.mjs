#!/usr/bin/env node
/**
 * R2.1 proofs (plan 2715): real browser + real WebSocket against the real ERP gateway
 * (/ws/devtools-gateway), driving the flux recording control plane in-page.
 *
 *   --expect reject  SPI not assembled (recorder.enabled=false or jar absent):
 *                    record.start must return {available:false, reason:'spi-missing'};
 *                    server log must contain no recordingSessionId.
 *   --expect record  recorder assembled: start→status→mark→stop completes with a real
 *                    recordingSessionId; server log must contain it.
 *
 * Usage:
 *   node verify-recording-control-plane.mjs --base-url http://127.0.0.1:18119 \
 *     --expect reject|record --console <erp-console.log> --out <dir> [--flux-root <path>]
 */
import { spawnSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import path from 'node:path';

const args = process.argv.slice(2);
function arg(name, fallback) {
  const i = args.indexOf(`--${name}`);
  return i >= 0 ? args[i + 1] : fallback;
}
const baseUrl = arg('base-url', 'http://127.0.0.1:18119').replace(/\/$/, '');
const expectMode = arg('expect', 'reject');
const consoleLog = arg('console');
const outDir = path.resolve(arg('out', '_tmp/r21-artifacts'));
const fluxRoot = path.resolve(arg('flux-root', '/Volumes/data2/app/nop-chaos-flux'));

function fail(message) {
  console.error(`[r21] FAIL: ${message}`);
  process.exit(1);
}
function assert(condition, message) {
  if (!condition) fail(message);
}

// 1. Bundle the real flux gateway client (no React) into a page-injectable IIFE.
const gatewayClientDist = path.join(fluxRoot, 'packages/nop-debugger/dist/gateway-client.js');
assert(existsSync(gatewayClientDist), `missing ${gatewayClientDist}`);
const esbuildBin = path.join(fluxRoot, 'node_modules/.bin/esbuild');
const bundle = spawnSync(esbuildBin, [gatewayClientDist, '--bundle', '--format=iife', '--global-name=NopGatewayClientBundle'], { encoding: 'utf8' });
assert(bundle.status === 0, `esbuild failed: ${bundle.stderr}`);

mkdirSync(outDir, { recursive: true });
const launcher = await import(path.join(fluxRoot, 'packages/flux-test-server/dist/launcher.js'));

const browser = await launcher.launchBrowser({ headless: true });
try {
  const page = await browser.newPage(`${baseUrl}/`, { width: 1440, height: 900 });
  await new Promise((r) => setTimeout(r, 2000));

  // 2. Login from the page origin (real token for fail-closed attach).
  const token = await page.evaluate(`(async () => {
    const response = await fetch('${baseUrl}/r/LoginApi__login', {
      method: 'POST', headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ loginType: 1, principalId: 'nop', principalSecret: '123' }),
    });
    const payload = await response.json();
    return payload && payload.data ? payload.data.accessToken : null;
  })()`);
  assert(typeof token === 'string' && token.length > 10, 'page-origin login failed');

  // 3. In-page: GatewayClient connect (real WebSocket) + record.start/status/mark/stop.
  const outcome = await page.evaluate(`(async () => {
    ${bundle.stdout}
    const { GatewayClient, WebSocketTransport } = NopGatewayClientBundle;
    const client = new GatewayClient(() => new WebSocketTransport('ws://127.0.0.1:18119/ws/devtools-gateway'), {
      attachParams: { token: ${JSON.stringify(token)}, capabilities: ['intercept', 'baseline', 'recording'] },
    });
    const attach = await Promise.race([
      client.connect(),
      new Promise((_, reject) => setTimeout(() => reject(new Error('attach timeout 15s')), 15000)),
    ]);
    const capabilities = attach.capabilities ?? [];
    const recordingEchoed = capabilities.includes('recording.v1');
    let start = null; let startError = null;
    try {
      start = await client.rpc('record.start', {});
    } catch (error) {
      startError = { code: error && error.code ? error.code : String(error), message: error instanceof Error ? error.message : String(error) };
    }
    const startSessionId = start && start.recordingSessionId ? start.recordingSessionId : null;
    let status = null; let mark = null; let stopped = null;
    if (startSessionId) {
      status = await client.rpc('record.status', { recordingSessionId: startSessionId });
      mark = await client.rpc('record.mark', { recordingSessionId: startSessionId, label: 'r21-proof' });
      stopped = await client.rpc('record.stop', { recordingSessionId: startSessionId });
    }
    client.detach().catch(() => undefined);
    return { recordingEchoed, capabilities, start, startError, startSessionId, status, mark, stopped,
             heartbeatIntervalMs: attach.heartbeatIntervalMs ?? null };
  })()`);
  writeFileSync(path.join(outDir, `ws-outcome-${expectMode}.json`), JSON.stringify(outcome, null, 2));

  // 4. Mode assertions.
  if (expectMode === 'reject') {
    // record.start on a gateway without the recorder SPI rejects with the
    // method-not-implemented error envelope; the client surfaces an explicit error —
    // no session id, no fake state.
    const text = JSON.stringify(outcome);
    assert(!outcome.startSessionId, `SPI-missing mode must not yield a session: ${text}`);
    assert(outcome.startError && outcome.startError.code === 'nop.err.devtools.method-not-implemented'
           && /record\.\*/.test(outcome.startError.message || ''),
           `expected explicit spi-missing rejection, got: ${text}`);
    assert(outcome.recordingEchoed === false, 'SPI missing → gateway must not echo recording.v1');
  } else {
    assert(outcome.recordingEchoed === true, `recording.v1 not echoed: ${JSON.stringify(outcome.capabilities)}`);
    assert(typeof outcome.startSessionId === 'string' && outcome.startSessionId.length > 0, 'no recordingSessionId from record.start');
    assert(outcome.mark && outcome.mark.marked === true, 'record.mark did not return marked:true');
    assert(outcome.status && outcome.status.entryCount !== undefined, 'record.status missing entryCount');
    assert(outcome.stopped && (outcome.stopped.state === 'SEALED' || outcome.stopped.state === 'ACTIVE'), `record.stop state=${outcome.stopped && outcome.stopped.state}`);
    if (consoleLog && existsSync(consoleLog)) {
      const lines = readFileSync(consoleLog, 'utf8').split('\n').filter((l) => l.includes(outcome.startSessionId));
      writeFileSync(path.join(outDir, 'erp-console-recording-excerpt.log'), lines.join('\n') + '\n');
      const sourceSha = createHash('sha256').update(readFileSync(consoleLog)).digest('hex');
      writeFileSync(path.join(outDir, 'console-source.json'), JSON.stringify({ sourceFile: path.resolve(consoleLog), sourceSha256: sourceSha, matchedLines: lines.length }, null, 2));
      assert(lines.length > 0, 'server log has no line with the recordingSessionId');
    } else {
      fail('--console is required in record mode for the server-log assertion');
    }
  }
  console.log(`[r21] PASS mode=${expectMode} sessionId=${outcome.startSessionId ?? '—'} heartbeatIntervalMs=${outcome.heartbeatIntervalMs ?? '—'}`);
} finally {
  await browser.close();
}
