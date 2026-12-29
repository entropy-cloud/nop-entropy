#!/usr/bin/env node
/**
 * R2.2 Phase 3 drill (plan 2716): disconnect grace + record.resume over a real
 * socket against the real ERP gateway.
 *
 *   1. client A: attach(recording) → record.start → upload one kind=session batch
 *   2. ABRUPT disconnect: close the socket WITHOUT session.detach → recorder moves
 *      the recording session to GRACE (nop.devtools.recorder.detach-grace-ms, 15s)
 *   3. client B (fresh socket/attach): record.resume(recordingSessionId) →
 *      {resumed:true, state:'ACTIVE'} → second kind=session upload on the rebound
 *      session succeeds → record.stop SEALED → export bundle holds both batches
 *   4. negative: resume on a session that was never detached must fail explicitly
 *
 * Usage: node verify-record-resume.mjs --base-url http://127.0.0.1:18119 --out <dir>
 */
import { spawnSync } from 'node:child_process';
import { existsSync, mkdirSync, writeFileSync, readdirSync, readFileSync, statSync } from 'node:fs';
import path from 'node:path';

const args = process.argv.slice(2);
function arg(name, fallback) {
  const i = args.indexOf(`--${name}`);
  return i >= 0 ? args[i + 1] : fallback;
}
const baseUrl = arg('base-url', 'http://127.0.0.1:18119').replace(/\/$/, '');
const outDir = path.resolve(arg('out', '_tmp/r22-artifacts'));
const fluxRoot = path.resolve(arg('flux-root', '/Volumes/data2/app/nop-chaos-flux'));

function fail(message) {
  console.error(`[r22-resume] FAIL: ${message}`);
  process.exit(1);
}
function assert(condition, message) {
  if (!condition) fail(message);
}

const esbuildBin = path.join(fluxRoot, 'node_modules/.bin/esbuild');
// 与 r22 merge drill 同法：两模块合并为单一 IIFE（分两个 global 会互相覆盖）
const entry = `
export * as GatewayClientMod from ${JSON.stringify(path.join(fluxRoot, 'packages/nop-debugger/dist/gateway-client.js'))};
export * as CorrelationMod from ${JSON.stringify(path.join(fluxRoot, 'packages/nop-debugger/dist/request-correlation.js'))};
`;
writeFileSync(path.join(outDir, 'resume-bundle-entry.mjs'), entry);
const result = spawnSync(esbuildBin, [path.join(outDir, 'resume-bundle-entry.mjs'), '--bundle', '--format=iife', '--global-name=NopBundle'], { encoding: 'utf8' });
assert(result.status === 0, `esbuild failed: ${result.stderr}`);
const bundle = result.stdout;

mkdirSync(outDir, { recursive: true });
const launcher = await import(path.join(fluxRoot, 'packages/flux-test-server/dist/launcher.js'));

const pageScript = String.raw`
  ${bundle}
  const { GatewayClientMod: { GatewayClient, WebSocketTransport }, CorrelationMod: { installRequestCorrelation } } = NopBundle;
  globalThis.__r22 = globalThis.__r22 || {};
  globalThis.__r22.connect = async (label) => {
    const login = await fetch('${baseUrl}/r/LoginApi__login', {
      method: 'POST', headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ loginType: 1, principalId: 'nop', principalSecret: '123' }),
    });
    const token = (await login.json()).data.accessToken;
    const client = new GatewayClient(() => new WebSocketTransport('ws://127.0.0.1:18119/ws/devtools-gateway'), {
      attachParams: { token, capabilities: ['intercept', 'baseline', 'recording'] }, rpcTimeoutMs: 8000,
    });
    const attach = await client.connect();
    globalThis['__client_' + label] = client;
    return { echoed: (attach.capabilities ?? []).includes('recording.v1'), gatewaySessionId: attach.sessionId };
  };
  globalThis.__r22.uploadBatch = async (label, recordingSessionId, tag) => {
    const client = globalThis['__client_' + label];
    const entries = [{ kind: 'frontend-event', recordingSessionId, interactionId: 'it-r22-resume', clientSeq: Date.now() % 100000, ts: Date.now(), tag }];
    return client.rpc('capture.upload', {
      id: 'sess-' + Date.now() + '-' + tag, kind: 'session', encoding: 'base64',
      mime: 'application/json', bytes: btoa(JSON.stringify(entries)),
    });
  };
`;

const browser = await launcher.launchBrowser({ headless: true });
try {
  const page = await browser.newPage(`${baseUrl}/`, { width: 1440, height: 900 });
  await new Promise((r) => setTimeout(r, 2000));
  await page.evaluate(pageScript);

  // negative first: fresh recording, resume without any disconnect → explicit failure
  const negative = await page.evaluate(`(async () => {
    const a = await globalThis.__r22.connect('neg');
    const start = await globalThis.__client_neg.rpc('record.start', {});
    let resumeError = null;
    try {
      await globalThis.__client_neg.rpc('record.resume', { recordingSessionId: start.recordingSessionId });
    } catch (error) {
      resumeError = { code: error && error.code ? error.code : String(error) };
    }
    await globalThis.__client_neg.rpc('record.abort', { recordingSessionId: start.recordingSessionId, reason: 'neg-test' });
    await globalThis.__client_neg.detach('neg-test');
    return { recordingSessionId: start.recordingSessionId, resumeError };
  })()`, 20000);
  writeFileSync(path.join(outDir, 'resume-negative.json'), JSON.stringify(negative, null, 2));
  console.log('[r22-resume] negative:', JSON.stringify(negative));
  assert(negative.resumeError, `resume without GRACE must fail explicitly, got success: ${JSON.stringify(negative)}`);

  // positive: start → abrupt disconnect → resume within the 15s grace window
  const positive = await page.evaluate(`(async () => {
    const a = await globalThis.__r22.connect('a');
    const start = await globalThis.__client_a.rpc('record.start', {});
    const batch1 = await globalThis.__r22.uploadBatch('a', start.recordingSessionId, 'before-disconnect');
    // ABRUPT disconnect: tear the transport without session.detach
    await globalThis.__client_a.detach;
    globalThis.__client_a.transport && globalThis.__client_a.transport.close();
    globalThis.__client_a.detach && (await globalThis.__client_a.detach('never-sent').catch(() => undefined));
    return { recordingSessionId: start.recordingSessionId, batch1, stateA: 'socket-closed' };
  })()`, 20000);
  assert(positive.batch1 && typeof positive.batch1.acceptedCount === 'number', `batch1 upload failed: ${JSON.stringify(positive.batch1)}`);
  console.log(`[r22-resume] batch1 accepted=${positive.batch1.acceptedCount}; reconnecting within grace…`);

  // give the server a beat to process the close (dropSession → GRACE)
  await new Promise((r) => setTimeout(r, 1500));

  const resumed = await page.evaluate(`(async (recordingSessionId) => {
    const b = await globalThis.__r22.connect('b');
    const resume = await globalThis.__client_b.rpc('record.resume', { recordingSessionId });
    const batch2 = await globalThis.__r22.uploadBatch('b', recordingSessionId, 'after-resume');
    const status = await globalThis.__client_b.rpc('record.status', { recordingSessionId });
    const stopped = await globalThis.__client_b.rpc('record.stop', { recordingSessionId });
    const exported = await globalThis.__client_b.rpc('record.export', { recordingSessionId, options: {} });
    globalThis.__client_b.detach && (await globalThis.__client_b.detach('done').catch(() => undefined));
    return { gatewaySessionIdB: b.gatewaySessionId, resume, batch2, status, stopped, exported };
  })('${positive.recordingSessionId}')`, 30000);
  writeFileSync(path.join(outDir, 'resume-outcome.json'), JSON.stringify({ negative, positive, resumed }, null, 2));

  assert(resumed.resume && resumed.resume.resumed === true, `resume failed: ${JSON.stringify(resumed.resume)}`);
  assert(resumed.batch2 && typeof resumed.batch2.acceptedCount === 'number', `post-resume upload failed: ${JSON.stringify(resumed.batch2)}`);
  assert(resumed.stopped && resumed.stopped.state === 'SEALED', `stop not SEALED: ${JSON.stringify(resumed.stopped)}`);

  const exportDir = resumed.exported && (resumed.exported.bundleDirRef ?? resumed.exported.bundleDir);
  assert(typeof exportDir === 'string' && existsSync(exportDir), `bundleDir missing: ${exportDir}`);
  const bundleFiles = [];
  (function walk(dir) {
    for (const name of readdirSync(dir)) {
      const full = path.join(dir, name);
      if (statSync(full).isDirectory()) walk(full);
      else bundleFiles.push(full);
    }
  })(exportDir);
  const all = bundleFiles.map((f) => readFileSync(f, 'utf8')).join('\n');
  const hasBothBatches = all.includes('before-disconnect') && all.includes('after-resume');
  writeFileSync(path.join(outDir, 'resume-bundle-assertions.json'), JSON.stringify({
    bundleDir: exportDir, files: bundleFiles.length, hasBothBatches,
  }, null, 2));
  assert(hasBothBatches, 'bundle must carry entries from both sides of the disconnect');
  console.log(`[r22-resume] PASS sessionId=${positive.recordingSessionId} bundleDir=${exportDir}`);
} finally {
  await browser.close();
}
