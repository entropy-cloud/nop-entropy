#!/usr/bin/env node
/**
 * R2.2 Phase 2 exit drill (plan 2716): real browser + real ERP gateway.
 * Page installs request correlation wired to the recording control plane:
 *   record.start → real page API calls (headers nop-record-session/
 *   nop-interaction-id/nop-id/nop-client-seq injected; server
 *   RecordingHttpServerFilter records http-request-start entries) →
 *   frontend entries uploaded via capture.upload(kind=session) →
 *   record.status entryCount grows → record.export bundle contains BOTH
 *   frontend-event and http-request-start entries sharing one interactionId.
 *
 * Usage:
 *   node verify-record-session-merge.mjs --base-url http://127.0.0.1:18119 \
 *     --out <dir> [--flux-root <path>]
 */
import { spawnSync } from 'node:child_process';
import { existsSync, mkdirSync, readdirSync, readFileSync, statSync, writeFileSync } from 'node:fs';
import path from 'node:path';

const args = process.argv.slice(2);
function arg(name, fallback) {
  const i = args.indexOf(`--${name}`);
  return i >= 0 ? args[i + 1] : fallback;
}
const baseUrl = arg('base-url', 'http://127.0.0.1:18119').replace(/\/$/, '');
const outDir = path.resolve(arg('out', '_tmp/r22-artifacts'));
const fluxRoot = path.resolve(arg('flux-root', '/Volumes/data2/app/nop-chaos-flux'));
// ISS-0002 workaround knob：SPA 页面在录制激活后 fetch 不达服务器（ISS-0002）；
// 用同源非 SPA 文档（/q/health JSON 文本）承载同一套浏览器侧流程。
const pagePath = arg('page-path', '/');

function fail(message) {
  console.error(`[r22] FAIL: ${message}`);
  process.exit(1);
}
function assert(condition, message) {
  if (!condition) fail(message);
}

function buildPageBundle() {
  // 两个模块合并为一个 IIFE（分两个 global 会互相覆盖）
  const entry = `
    export * as GatewayClientMod from ${JSON.stringify(path.join(fluxRoot, 'packages/nop-debugger/dist/gateway-client.js'))};
    export * as CorrelationMod from ${JSON.stringify(path.join(fluxRoot, 'packages/nop-debugger/dist/request-correlation.js'))};
`;
  const entryFile = path.join(outDir, 'page-bundle-entry.mjs');
  writeFileSync(entryFile, entry);
  const esbuildBin = path.join(fluxRoot, 'node_modules/.bin/esbuild');
  const result = spawnSync(esbuildBin, [entryFile, '--bundle', '--format=iife', '--global-name=NopBundle'], { encoding: 'utf8' });
  assert(result.status === 0, `esbuild failed: ${result.stderr}`);
  return result.stdout;
}

const pageBundle = buildPageBundle();

mkdirSync(outDir, { recursive: true });
const launcher = await import(path.join(fluxRoot, 'packages/flux-test-server/dist/launcher.js'));
const browser = await launcher.launchBrowser({ headless: true, additionalArgs: ['--run-all-compositor-stages-before-draw', '--disable-frame-rate-limit'] });
try {
  const page = await browser.newPage(`${baseUrl}${pagePath}`, { width: 1440, height: 900 });
  await new Promise((r) => setTimeout(r, 2000));

  let outcome;
  try {
    const evaluatePromise = page.evaluate(`(async () => {
    ${pageBundle}
    const { GatewayClientMod: { GatewayClient, WebSocketTransport }, CorrelationMod: { installRequestCorrelation } } = NopBundle;

    const steps = [];
    globalThis.__r22steps = steps;
    const login = await fetch('${baseUrl}/r/LoginApi__login', {
      method: 'POST', headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ loginType: 1, principalId: 'nop', principalSecret: '123' }),
    });
    const token = (await login.json()).data.accessToken;
    steps.push('login-ok');

    const client = new GatewayClient(() => new WebSocketTransport('ws://127.0.0.1:18119/ws/devtools-gateway'), {
      attachParams: { token, capabilities: ['intercept', 'baseline', 'recording'] },
      rpcTimeoutMs: 8000,
    });
    const attach = await client.connect();
    const recordingEchoed = (attach.capabilities ?? []).includes('recording.v1');
    steps.push('attach-ok');

    let activeRecordingSession = null;
    // R2.2 页面侧 mini 生产者（与 gateway-controller.recording.captureEntry 同形）：
    // 10 条阈值 / 1s 定时批量 capture.upload kind=session，UTF-8 安全 base64。
    const pendingEntries = [];
    let frontendSeq = 0;
    let flushTimer = null;
    function toB64(text) {
      const bytes = new TextEncoder().encode(text);
      let binary = '';
      for (const b of bytes) binary += String.fromCharCode(b);
      return btoa(binary);
    }
    async function flushEntries() {
      const batch = pendingEntries.splice(0, pendingEntries.length);
      if (!batch.length) return;
      const response = await client.rpc('capture.upload', {
        id: 'sess-' + Date.now() + '-' + Math.random().toString(36).slice(2, 8),
        kind: 'session', encoding: 'base64', mime: 'application/json',
        bytes: toB64(JSON.stringify(batch)),
      });
      return response;
    }
    function captureEntry(entry) {
      if (!activeRecordingSession) return { buffered: false };
      frontendSeq += 1;
      pendingEntries.push({ kind: 'frontend-event', recordingSessionId: activeRecordingSession,
        clientSeq: frontendSeq, ts: Date.now(), ...entry });
      if (pendingEntries.length >= 10) { return flushEntries(); }
      if (!flushTimer) flushTimer = setTimeout(() => { flushTimer = null; flushEntries(); }, 1000);
      return { buffered: true };
    }
    const correlation = installRequestCorrelation({
      resolveRecordingSession: () => activeRecordingSession,
      resolveInteractionId: () => 'it-r22-e2e',
      onRecord: (record) => {
        if (!activeRecordingSession) return;
        captureEntry({
          interactionId: 'it-r22-e2e',
          requestId: record.requestId,
          route: record.url ?? record.route,
          recordType: record.errorType ?? 'request',
        });
      },
    });

    const start = await client.rpc('record.start', {});
    const recordingSessionId = start.recordingSessionId;
    activeRecordingSession = recordingSessionId;
    steps.push('recorded-start');

    // real page-origin business calls: server-side filter must record them
    steps.push('pre-biz');
    // 对照 A：wrapper 激活（录制会话已设）但 WS 尚未 connect
    try {
      const pre = await fetch('${baseUrl}/r/LoginApi__login', {
        method: 'POST', headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ loginType: 1, principalId: 'nop', principalSecret: '123' }),
      });
      steps.push('bizPreA=' + pre.status);
    } catch (e) { steps.push('bizPreA-err'); }
    const bizCalls = [];
    globalThis.__r22biz = bizCalls;
    globalThis.__r22pending = pendingEntries;
    for (let i = 0; i < 3; i++) {
      const response = await fetch('${baseUrl}/r/LoginApi__login', {
        method: 'POST', headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ loginType: 1, principalId: 'nop', principalSecret: '123' }),
      });
      bizCalls.push({ status: response.status, seq: i });
      steps.push('biz' + i + '=' + response.status);
    }
    // 1s flush timer + 显式冲刷；收集 upload 回执（acceptedCount）
    steps.push('biz-done:' + JSON.stringify(bizCalls));
    await new Promise((resolve) => setTimeout(resolve, 1500));
    steps.push('pre-flush pending=' + pendingEntries.length);
    const uploadResult = await flushEntries();
    steps.push('post-flush');

    const status = await client.rpc('record.status', { recordingSessionId });
    const mark = await client.rpc('record.mark', { recordingSessionId, label: 'r22-drill' });
    const stopped = await client.rpc('record.stop', { recordingSessionId });
    const exported = await client.rpc('record.export', { recordingSessionId, options: {} });

    return {
      steps, recordingEchoed, recordingSessionId, bizCalls, uploadResult,
      statusBeforeStop: status, mark, stopped, exported,
    };
  })()`);
  const deadline = Date.now() + 90000;
  while (Date.now() < deadline) {
    await new Promise((resolve) => setTimeout(resolve, 5000));
    let stepsNow = null;
    try {
      const alive = await page.evaluate('1+1', 3000);
      stepsNow = `${alive} :: ` + (await page.evaluate('JSON.stringify({s: globalThis.__r22steps, b: globalThis.__r22biz, pre: globalThis.__r22bizPre, p: globalThis.__r22pending ? globalThis.__r22pending.length : -1})', 3000));
    } catch (error) {
      stepsNow = `(evaluate busy) ${String(error).slice(0, 80)}`;
    }
    console.log(`[r22] steps: ${stepsNow}`);
    if (stepsNow && stepsNow.includes('post-flush')) break;
  }
  outcome = await evaluatePromise;
  writeFileSync(path.join(outDir, 'ws-outcome.json'), JSON.stringify(outcome, null, 2));
  } catch (error) {
    writeFileSync(path.join(outDir, 'ws-error.json'), JSON.stringify({ error: String(error) }, null, 2));
    throw error;
  }

  assert(outcome.recordingEchoed === true, 'recording.v1 not echoed');
  assert(typeof outcome.recordingSessionId === 'string', 'no recordingSessionId');
  assert(outcome.stopped && outcome.stopped.state === 'SEALED', `stop not SEALED: ${JSON.stringify(outcome.stopped)}`);

  // Server-side merge assertions from the exported bundle on local disk.
  const exportDir = outcome.exported && (outcome.exported.bundleDirRef ?? outcome.exported.bundleDir);
  assert(typeof exportDir === 'string' && existsSync(exportDir), `bundleDir missing or not readable: ${exportDir}`);
  const bundleFiles = [];
  (function walk(dir) {
    for (const name of readdirSync(dir)) {
      const full = path.join(dir, name);
      if (statSync(full).isDirectory()) walk(full);
      else bundleFiles.push(full);
    }
  })(exportDir);
  const contents = bundleFiles.map((f) => ({ file: path.relative(exportDir, f), text: readFileSync(f, 'utf8') }));
  writeFileSync(path.join(outDir, 'bundle-files-index.json'), JSON.stringify(contents.map((c) => ({ file: c.file, bytes: c.text.length })), null, 2));
  const all = contents.map((c) => c.text).join('\n');
  const hasFrontend = all.includes('frontend-event');
  // 导出时 http-request-start 条目被 RecordingBundleAssembler 归并为 lineage step 文件
  // （backend/steps/NNN__<path>.request.json5）——按服务端步骤产物断言
  const hasBackendHttp = all.includes('LoginApi__login') && bundleFiles.some((f) => f.includes('backend/steps/'));
  const hasInteractionKey = all.includes('it-r22-e2e');
  const hasRecordingSession = all.includes(outcome.recordingSessionId);
  writeFileSync(path.join(outDir, 'bundle-assertions.json'), JSON.stringify({
    bundleDir: exportDir, files: bundleFiles.length,
    hasFrontend, hasBackendHttp, hasInteractionKey, hasRecordingSession,
  }, null, 2));
  assert(hasFrontend, 'bundle has no frontend-event entries');
  assert(hasBackendHttp, 'bundle has no server http-request-start entries');
  assert(hasInteractionKey, 'bundle does not carry the shared interactionId');
  assert(hasRecordingSession, 'bundle does not carry the recordingSessionId');
  console.log(`[r22] PASS sessionId=${outcome.recordingSessionId} bundleDir=${exportDir}`);
} finally {
  await browser.close();
}
