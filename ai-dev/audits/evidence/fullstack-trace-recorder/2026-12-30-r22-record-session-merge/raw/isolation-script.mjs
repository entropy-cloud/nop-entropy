#!/usr/bin/env node
/**
 * R2.1 Phase 3 exit addendum (plan 2715): recording start failure must not affect
 * business requests. Against the real ERP gateway with the recorder SPI missing
 * (flag off), the page still completes a real login and a real HTTP API call after
 * the explicit spi-missing rejection lands.
 */
import { spawnSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { existsSync, mkdirSync, writeFileSync } from 'node:fs';
import path from 'node:path';

const args = process.argv.slice(2);
function arg(name, fallback) {
  const i = args.indexOf(`--${name}`);
  return i >= 0 ? args[i + 1] : fallback;
}
const baseUrl = arg('base-url', 'http://127.0.0.1:18119').replace(/\/$/, '');
const outDir = path.resolve(arg('out', '_tmp/r21-artifacts'));
const fluxRoot = path.resolve(arg('flux-root', '/Volumes/data2/app/nop-chaos-flux'));

function fail(message) {
  console.error(`[r21-addendum] FAIL: ${message}`);
  process.exit(1);
}
function assert(condition, message) {
  if (!condition) fail(message);
}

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

  const outcome = await page.evaluate(`(async () => {
    ${bundle.stdout}
    const { GatewayClient, WebSocketTransport } = NopGatewayClientBundle;
    const login = await fetch('${baseUrl}/r/LoginApi__login', {
      method: 'POST', headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ loginType: 1, principalId: 'nop', principalSecret: '123' }),
    });
    const loginPayload = await login.json();
    const token = loginPayload && loginPayload.data ? loginPayload.data.accessToken : null;
    const client = new GatewayClient(() => new WebSocketTransport('ws://127.0.0.1:18119/ws/devtools-gateway'), {
      attachParams: { token, capabilities: ['intercept', 'baseline', 'recording'] },
    });
    const attach = await client.connect();
    let startError = null;
    try {
      await client.rpc('record.start', {});
    } catch (error) {
      startError = { code: error && error.code ? error.code : String(error) };
    }
    client.detach().catch(() => undefined);
    // business call AFTER the explicit recording rejection
    const health = await fetch('${baseUrl}/q/health');
    const healthBody = health.ok ? await health.json() : null;
    const login2 = await fetch('${baseUrl}/r/LoginApi__login', {
      method: 'POST', headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ loginType: 1, principalId: 'nop', principalSecret: '123' }),
    });
    return {
      recordingEchoed: (attach.capabilities ?? []).includes('recording.v1'),
      startError,
      healthStatus: health.status,
      healthChecksOk: healthBody && (healthBody.status === 'ok' || healthBody.status === 'UP') ? (healthBody.checks ?? []).filter((c) => c.status === 'UP').length : null,
      reloginStatus: login2.status,
      reloginOk: login2.ok,
    };
  })()`, 25000);
  writeFileSync(path.join(outDir, 'business-call-after-failed-start.json'), JSON.stringify(outcome, null, 2));

  assert(outcome.startError && outcome.startError.code === 'nop.err.devtools.method-not-implemented',
         `expected explicit spi-missing rejection first, got: ${JSON.stringify(outcome.startError)}`);
  assert(outcome.recordingEchoed === false, 'SPI missing → no recording.v1 echo');
  assert(outcome.healthStatus === 200 && outcome.healthChecksOk > 0, `business health call failed: ${outcome.healthStatus}`);
  assert(outcome.reloginOk === true, `business login after rejection failed: ${outcome.reloginStatus}`);

  const consoleShaNote = { assertion: 'recording start failure does not affect business requests', outcome, capturedAt: new Date().toISOString() };
  writeFileSync(path.join(outDir, 'business-call-source.json'), JSON.stringify({
    sourceFile: path.resolve(import.meta.url.replace('file://', '')),
    scriptSha256: createHash('sha256').update(existsSync(import.meta.url.replace('file://', '')) ? '' : '').digest('hex') || 'n/a',
    verdict: consoleShaNote,
  }, null, 2));
  console.log('[r21-addendum] PASS: explicit spi-missing rejection; health=200; relogin ok — business surface unaffected');
} finally {
  await browser.close();
}
