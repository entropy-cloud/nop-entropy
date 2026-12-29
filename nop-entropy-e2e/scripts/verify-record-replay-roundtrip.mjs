#!/usr/bin/env node
/**
 * R2.3 Phase 2 exit drill (plan 2717): browser→gateway→recorder→export→clear→
 * host-side replay roundtrip on the real ERP app.
 *   record.start → 1× transactional write (POST /r/ErpMdPartner__save, unique code)
 *   + 1× business query (POST /graphql ErpMdPartner__findList) → stop → export →
 *   ReplayDriver__clearEntity (fresh-but-seeded) → ReplayDriver__replay(bundleDir) →
 *   assertions: gap inspection BEFORE replay (http-raw would abort replay), all
 *   steps matched, no blocking-for-h2, replayed write row present again.
 *
 * Usage:
 *   node verify-record-replay-roundtrip.mjs --base-url http://127.0.0.1:18119 \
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
const outDir = path.resolve(arg('out', '_tmp/r23-artifacts'));
mkdirSync(outDir, { recursive: true });
const fluxRoot = path.resolve(arg('flux-root', '/Volumes/data2/app/nop-chaos-flux'));
const pagePath = arg('page-path', '/');

function fail(message) {
  console.error(`[r23] FAIL: ${message}`);
  process.exit(1);
}
function assert(condition, message) {
  if (!condition) fail(message);
}

function buildPageBundle() {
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

const gql = async (token, query) => {
  const response = await fetch(`${baseUrl}/graphql`, {
    method: 'POST', headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` },
    body: JSON.stringify({ query }),
  });
  return { status: response.status, body: await response.json() };
};

try {
  const page = await browser.newPage(`${baseUrl}${pagePath}`, { width: 1440, height: 900 });
  await new Promise((r) => setTimeout(r, 2000));

  const code = 'R23-' + Date.now();
  const evaluatePromise = page.evaluate(`(async () => {
    ${pageBundle}
    const { GatewayClientMod: { GatewayClient, WebSocketTransport }, CorrelationMod: { installRequestCorrelation } } = NopBundle;

    const steps = [];
    globalThis.__r23steps = steps;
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
      if (!batch.length) return null;
      return client.rpc('capture.upload', {
        id: 'sess-' + Date.now() + '-' + Math.random().toString(36).slice(2, 8),
        kind: 'session', encoding: 'base64', mime: 'application/json',
        bytes: toB64(JSON.stringify(batch)),
      });
    }
    function captureEntry(entry) {
      if (!activeRecordingSession) return;
      frontendSeq += 1;
      pendingEntries.push({ kind: 'frontend-event', recordingSessionId: activeRecordingSession,
        clientSeq: frontendSeq, ts: Date.now(), ...entry });
      if (pendingEntries.length >= 10) { flushEntries(); return; }
      if (!flushTimer) flushTimer = setTimeout(() => { flushTimer = null; flushEntries(); }, 1000);
    }
    const correlation = installRequestCorrelation({
      resolveRecordingSession: () => activeRecordingSession,
      resolveInteractionId: () => 'it-r23-e2e',
      onRecord: (record) => {
        if (!activeRecordingSession) return;
        captureEntry({
          interactionId: 'it-r23-e2e',
          requestId: record.requestId,
          route: record.url ?? record.route,
          recordType: record.errorType ?? 'request',
        });
      },
    });

    // R2.3：录制前先 fresh-but-seeded 清空（清除其他会话残留行）——回放期重复同一
    // 清空后，查询步骤的行集才与录制期一致（可确定匹配）
    const preClear = await fetch('${baseUrl}/graphql', {
      method: 'POST', headers: { 'Content-Type': 'application/json', Authorization: 'Bearer ' + token },
      body: JSON.stringify({ query: '{ ReplayDriver__clearEntity(entity:"ErpMdPartner") }' }),
    });
    steps.push('pre-clear=' + preClear.status);

    const start = await client.rpc('record.start', {});
    const recordingSessionId = start.recordingSessionId;
    activeRecordingSession = recordingSessionId;
    steps.push('recorded-start');

    // atomic op 1: transactional write (unique code)
    const save = await fetch('${baseUrl}/r/ErpMdPartner__save', {
      method: 'POST', headers: { 'Content-Type': 'application/json', Authorization: 'Bearer ' + token },
      body: JSON.stringify({ data: { code: '${code}', name: 'r23-drill', partnerType: 'CUSTOMER', status: 'ACTIVE' } }),
    });
    steps.push('save=' + save.status);

    // atomic op 2: business query
    const list = await fetch('${baseUrl}/graphql', {
      method: 'POST', headers: { 'Content-Type': 'application/json', Authorization: 'Bearer ' + token },
      body: JSON.stringify({ query: '{ ErpMdPartner__findList{ id code } }' }),
    });
    steps.push('findList=' + list.status);

    await new Promise((resolve) => setTimeout(resolve, 1500));
    const uploadResult = await flushEntries();
    steps.push('flushed');

    const status = await client.rpc('record.status', { recordingSessionId });
    const stopped = await client.rpc('record.stop', { recordingSessionId });
    const exported = await client.rpc('record.export', { recordingSessionId, options: {} });
    steps.push('exported');

    return { steps, recordingEchoed, recordingSessionId, code: '${code}', uploadResult, statusBeforeStop: status, stopped, exported, token };
  })()`);
  const deadline = Date.now() + 90000;
  while (Date.now() < deadline) {
    await new Promise((resolve) => setTimeout(resolve, 5000));
    let stepsNow = null;
    try {
      stepsNow = await page.evaluate('JSON.stringify(globalThis.__r23steps)', 3000);
    } catch (error) {
      stepsNow = `(evaluate busy) ${String(error).slice(0, 80)}`;
    }
    console.log(`[r23] steps: ${stepsNow}`);
    if (stepsNow && stepsNow.includes('exported')) break;
  }
  const outcome = await evaluatePromise;
  writeFileSync(path.join(outDir, 'ws-outcome.json'), JSON.stringify(outcome, null, 2));
  const token = outcome.token;

  assert(outcome.recordingEchoed === true, 'recording.v1 not echoed');
  assert(outcome.stopped && outcome.stopped.state === 'SEALED', `stop not SEALED: ${JSON.stringify(outcome.stopped)}`);
  const exportDir = outcome.exported && (outcome.exported.bundleDirRef ?? outcome.exported.bundleDir);
  assert(typeof exportDir === 'string' && existsSync(exportDir), `bundleDir missing: ${exportDir}`);

  // four-layer correlation assertions (reuse r22 method)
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
  const hasBackendHttp = all.includes('ErpMdPartner__save') && bundleFiles.some((f) => f.includes('backend/steps/'));
  const hasQuery = all.includes('findList');
  const hasInteractionKey = all.includes('it-r23-e2e');
  const blockingGaps = contents.filter((c) => c.text.includes('blocking-for-h2')).map((c) => c.file);
  writeFileSync(path.join(outDir, 'bundle-assertions.json'), JSON.stringify({
    bundleDir: exportDir, files: bundleFiles.length,
    hasFrontend, hasBackendHttp, hasQuery, hasInteractionKey, blockingGaps,
  }, null, 2));
  assert(hasFrontend, 'bundle has no frontend-event entries');
  assert(hasBackendHttp, 'bundle has no server save step');
  assert(hasQuery, 'bundle has no findList step');
  assert(hasInteractionKey, 'bundle missing interactionId');
  // gap inspection BEFORE replay: http-raw steps would make replay throw
  assert(blockingGaps.length === 0, `blocking-for-h2 present in: ${blockingGaps.join(',')}`);

  // clear data (fresh-but-seeded), then host-side replay via ReplayDriver
  const clear = await gql(token, `{ ReplayDriver__clearEntity(entity:"ErpMdPartner") }`);
  writeFileSync(path.join(outDir, 'clear-outcome.json'), JSON.stringify(clear, null, 2));
  assert(clear.status === 200 && clear.body.data && String(clear.body.data.ReplayDriver__clearEntity).includes('deleted='), `clearEntity failed: ${JSON.stringify(clear.body).slice(0, 200)}`);

  const replay = await gql(token, `{ ReplayDriver__replay(bundleDir:"${exportDir}") }`);
  writeFileSync(path.join(outDir, 'replay-outcome.json'), JSON.stringify(replay, null, 2));
  assert(replay.status === 200, `replay HTTP ${replay.status}: ${JSON.stringify(replay.body).slice(0, 300)}`);
  const replayData = JSON.parse(replay.body.data.ReplayDriver__replay);
  assert(replayData.allMatched === true, `replay not allMatched: ${JSON.stringify(replayData).slice(0, 400)}`);
  assert(replayData.stepCount > 0, 'replay replayed 0 steps');

  // replayed write row present again with the same business code
  const after = await gql(token, '{ ErpMdPartner__findList{ id code } }');
  const codes = (after.body?.data?.ErpMdPartner__findList ?? []).map((r) => r.code);
  writeFileSync(path.join(outDir, 'after-replay.json'), JSON.stringify({ status: after.status, codes }, null, 2));
  assert(codes.includes(outcome.code), `replayed row missing after replay: ${codes.join(',')}`);

  console.log(`[r23] PASS sessionId=${outcome.recordingSessionId} bundleDir=${exportDir} steps=${replayData.stepCount} allMatched=${replayData.allMatched}`);
} finally {
  await browser.close();
}
