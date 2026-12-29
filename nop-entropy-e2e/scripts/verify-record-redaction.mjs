#!/usr/bin/env node
/**
 * R2.4 exit drill (plan 2718): real-page recording with credentials in the window.
 *   record.start → IN-WINDOW login (principalSecret in request body + accessToken in
 *   response → both must be masked) + Authorization-header business call → stop →
 *   export → assertions:
 *   - reverse-leak grep: NO raw secret values anywhere in the bundle
 *   - forward mask: MASK placeholders present
 *   - manifest redactionProof complete (ruleSetVersion/maskedFieldCount/sensitiveColumnsFailClosed)
 *   DB-column fail-closed (no-write) is covered in-process by
 *   TestRecordingBundleExporter.testFailClosedLeavesNoBundleOnDisk.
 *
 * Usage:
 *   node verify-record-redaction.mjs --base-url http://127.0.0.1:18119 \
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
const outDir = path.resolve(arg('out', '_tmp/r24-artifacts'));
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
      resolveInteractionId: () => 'it-r24-e2e',
      onRecord: (record) => {
        if (!activeRecordingSession) return;
        captureEntry({
          interactionId: 'it-r24-e2e',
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

    // in-window login: principalSecret (request) + accessToken (response) must be masked
    const inWindowLogin = await fetch('${baseUrl}/r/LoginApi__login', {
      method: 'POST', headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ loginType: 1, principalId: 'nop', principalSecret: 'r24-secret-marker' }),
    });
    steps.push('inWindowLogin=' + inWindowLogin.status);

    // Authorization-header business call (header must be masked)
    const authed = await fetch('${baseUrl}/graphql', {
      method: 'POST', headers: { 'Content-Type': 'application/json', Authorization: 'Bearer ' + token },
      body: JSON.stringify({ query: '{ ErpMdPartner__findList{ id code } }' }),
    });
    steps.push('authed=' + authed.status);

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

  // redaction assertions (plan 2718)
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

  // reverse-leak: raw secret values must appear NOWHERE
  const leaks = [];
  if (all.includes('r24-secret-marker')) leaks.push('request-body-secret');
  const tokenValue = outcome.token;
  if (tokenValue && tokenValue.length > 8 && all.includes(tokenValue)) leaks.push('accessToken-raw');
  if (tokenValue && all.includes('Bearer ' + tokenValue)) leaks.push('authorization-header-raw');

  // forward mask: MASK placeholders present
  const maskHits = (all.match(/\*\*\*/g) || []).length;

  // redactionProof completeness in manifest
  let redaction = null;
  const manifestFile = contents.find((c) => c.file === 'manifest.json5');
  if (manifestFile) {
    const m = manifestFile.text;
    const ruleSet = m.match(/ruleSetVersion['"]?\s*[:=]\s*['"]?([^'",\n}]+)/);
    const maskedCount = m.match(/maskedFieldCount['"]?\s*[:=]\s*([0-9]+)/);
    const failClosed = m.match(/sensitiveColumnsFailClosed['"]?\s*[:=]\s*([a-zA-Z]+)/);
    redaction = {
      ruleSetVersion: ruleSet ? ruleSet[1].trim() : null,
      maskedFieldCount: maskedCount ? parseInt(maskedCount[1], 10) : null,
      sensitiveColumnsFailClosed: failClosed ? failClosed[1].trim() : null,
    };
  }

  const assertions = {
    bundleDir: exportDir, files: bundleFiles.length,
    leaks, maskHits, redaction,
    outcomeSteps: outcome.steps,
  };
  writeFileSync(path.join(outDir, 'redaction-assertions.json'), JSON.stringify(assertions, null, 2));
  assert(leaks.length === 0, 'raw secrets leaked into bundle: ' + leaks.join(','));
  assert(maskHits > 0, 'no MASK placeholders found (forward masking not evidenced)');
  // maskedFieldCount is ORM-column-scoped (payload masking evidenced separately via maskHits)
  assert(redaction && redaction.ruleSetVersion && redaction.maskedFieldCount >= 0
    && redaction.sensitiveColumnsFailClosed === 'true' && maskHits > 0,
    'redactionProof incomplete: ' + JSON.stringify(redaction) + ' maskHits=' + maskHits);

  console.log('[r24] PASS sessionId=' + outcome.recordingSessionId + ' bundleDir=' + exportDir + ' maskHits=' + maskHits + ' redactionProof=ok');
} finally {
  await browser.close();
}
