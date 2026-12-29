#!/usr/bin/env node
/**
 * R1.4 error→trace drill (plan 2714, roadmap R1.4 / P1 Exit).
 *
 * Real Chrome (flux-test-server launcher) opens the real ERP page, installs the R1.2
 * browser correlation layer (bundled from the flux build output), and drives:
 *   1. real login + duplicate-code ErpMdPartner__save over real HTTP → HTTP 500
 *   2. api-failure record carries browser-generated requestId/traceId
 *   3. DevTrace__getTrace(traceId) (polled) returns the SERVER/graphql/Biz/JDBC tree
 *   4. three-way traceId consistency (browser record == getTrace tree == backend log
 *      lines) and requestId consistency (browser record == log lines)
 *   5. JS-only counter-case: pure exception record carries no request keys
 *
 * Usage:
 *   node verify-error-trace-drill.mjs --base-url http://127.0.0.1:18119 \
 *     --console <erp-console.log> --out <artifact-dir> [--flux-root <path>]
 *
 * Exit code 0 = drill passed with all consistency assertions.
 */
import { spawnSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const args = process.argv.slice(2);
function arg(name, fallback) {
  const i = args.indexOf(`--${name}`);
  return i >= 0 ? args[i + 1] : fallback;
}
const baseUrl = (arg('base-url', 'http://127.0.0.1:18119')).replace(/\/$/, '');
const consoleLog = arg('console');
const outDir = path.resolve(arg('out', '_tmp/r14-drill-artifacts'));
const fluxRoot = path.resolve(arg('flux-root', '/Volumes/data2/app/nop-chaos-flux'));
const scriptDir = path.dirname(fileURLToPath(import.meta.url));

const launcher = await import(path.join(fluxRoot, 'packages/flux-test-server/dist/launcher.js'));
const esbuildBin = path.join(fluxRoot, 'node_modules/.bin/esbuild');

function sha256(data) {
  return createHash('sha256').update(data).digest('hex');
}

function fail(message) {
  console.error(`[r14-drill] FAIL: ${message}`);
  process.exit(1);
}

function assert(condition, message) {
  if (!condition) fail(message);
}

// 1. Bundle the real correlation module into a page-injectable IIFE.
const moduleDist = path.join(fluxRoot, 'packages/nop-debugger/dist/request-correlation.js');
assert(existsSync(moduleDist), `missing ${moduleDist} (build @nop-chaos/nop-debugger first)`);
const bundle = spawnSync(esbuildBin, [moduleDist, '--bundle', '--format=iife', '--global-name=NopRequestCorrelation'], {
  encoding: 'utf8',
});
assert(bundle.status === 0, `esbuild failed: ${bundle.stderr}`);
const injectSource = `${bundle.stdout}\nwindow.__r14Correlation = (function(){
  let handle = null;
  return {
    install(options) { if (!handle) handle = NopRequestCorrelation.installRequestCorrelation(options); return true; },
    records() { return handle ? handle.getRecords() : []; },
  };
})();`;

mkdirSync(outDir, { recursive: true });

// 2. Launch real Chrome and open the real ERP page.
const browser = await launcher.launchBrowser({ headless: true });
try {
  const page = await browser.newPage(`${baseUrl}/`, { width: 1440, height: 900 });
  await new Promise((r) => setTimeout(r, 2000)); // let the page shell settle

  const installResult = await page.evaluate(`(function(){
    ${injectSource}
    return window.__r14Correlation.install({ buildVersion: 'r14-drill' });
  })()`);
  assert(installResult === true, 'correlation layer install failed');

  // 3. Real login from the page origin.
  const login = await page.evaluate(`(async () => {
    const response = await fetch('${baseUrl}/r/LoginApi__login', {
      method: 'POST', headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ loginType: 1, principalId: 'nop', principalSecret: '123' }),
    });
    const payload = await response.json();
    return payload && payload.data ? payload.data.accessToken : null;
  })()`);
  assert(typeof login === 'string' && login.length > 10, 'page-origin login failed');

  const code = `R14-DRILL-${Date.now().toString(36).toUpperCase()}`;

  // 4. Trigger the duplicate-code business error over real page-origin HTTP (HTTP 500):
  const triggerReal = await page.evaluate(`(async () => {
    const token = ${JSON.stringify(login)};
    async function save() {
      const response = await fetch('${baseUrl}/r/ErpMdPartner__save', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', Authorization: 'Bearer ' + token },
        body: JSON.stringify({ data: { code: ${JSON.stringify(code)}, name: 'R1.4 drill', partnerType: 'CUSTOMER', status: 'ACTIVE' } }),
      });
      const body = await response.text();
      return { status: response.status, body: body.slice(0, 400) };
    }
    const first = await save();
    const second = await save();
    return { firstStatus: first.status, firstBody: first.body.slice(0, 160), failureStatus: second.status, failureBody: second.body.slice(0, 200) };
  })()`);
  writeFileSync(path.join(outDir, 'trigger.json'), JSON.stringify(triggerReal, null, 2));
  assert(triggerReal.failureStatus >= 400, `expected HTTP >=400 on duplicate save, got ${triggerReal.failureStatus} (first=${triggerReal.firstStatus})`);

  // 5. JS-only counter-case BEFORE reading records: pure exception, no request.
  await page.evaluate(`(function(){ window.dispatchEvent(new ErrorEvent('error', { message: 'r14 js-only exception', error: new Error('r14 js-only exception') })); return true; })()`);

  // 6. Read browser records.
  const records = await page.evaluate(`window.__r14Correlation.records()`);
  writeFileSync(path.join(outDir, 'browser-records.json'), JSON.stringify(records, null, 2));

  const apiFailure = [...records].reverse().find((r) => r.errorType === 'api-failure'
    && typeof r.message === 'string' && r.message.includes('/r/ErpMdPartner__save'));
  assert(apiFailure, 'no api-failure record for the duplicate save');
  assert(/^[0-9a-f-]{36}$/.test(apiFailure.requestId ?? ''), `bad requestId ${apiFailure.requestId}`);
  assert(/^[0-9a-f]{32}$/.test(apiFailure.traceId ?? ''), `bad traceId ${apiFailure.traceId}`);

  const jsOnly = [...records].reverse().find((r) => r.errorType === 'js-exception'
    && r.message === 'r14 js-only exception');
  assert(jsOnly, 'no js-exception record for the js-only probe');
  assert(jsOnly.requestId === undefined && jsOnly.traceId === undefined,
    'js-only record must not carry request keys (no fake backend correlation)');
  const jsWithKeys = records.find((r) => r.errorType === 'js-exception' && (r.requestId || r.traceId));
  assert(!jsWithKeys, 'fake-correlated js record present');

  // 7. getTrace with polling (host BatchSpanProcessor flushes asynchronously).
  let trace = null;
  const deadline = Date.now() + 15_000;
  while (Date.now() < deadline) {
    const result = await page.evaluate(`(async () => {
      const response = await fetch('${baseUrl}/r/DevTrace__getTrace', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', Authorization: 'Bearer ' + ${JSON.stringify(login)} },
        body: JSON.stringify({ traceId: ${JSON.stringify(apiFailure.traceId)}, limit: 100 }),
      });
      return response.json();
    })()`);
    if (result && result.data && result.data.found) { trace = result.data; break; }
    await new Promise((r) => setTimeout(r, 1000));
  }
  assert(trace, `getTrace never found traceId ${apiFailure.traceId} within 15s`);
  writeFileSync(path.join(outDir, 'gettrace-response.json'), JSON.stringify({ traceId: apiFailure.traceId, data: trace }, null, 2));

  const spanNames = trace.spans.map((s) => s.name);
  for (const expected of ['POST /r/{operationName}', 'graphql.operation', 'ErpMdPartner__save']) {
    assert(spanNames.includes(expected), `span tree missing ${expected}; got ${JSON.stringify(spanNames)}`);
  }
  assert(trace.spans.some((s) => (s.name || '').startsWith('jdbc.')), 'span tree missing JDBC spans');
  assert(trace.spans.every((s) => s.traceId === apiFailure.traceId), 'span tree traceId mismatch');

  // 8. Backend log consistency (traceId three-way + requestId browser↔log).
  let logLines = [];
  let consoleExcerpt = '';
  if (consoleLog && existsSync(consoleLog)) {
    const text = readFileSync(consoleLog, 'utf8');
    for (const line of text.split('\n')) {
      if (line.includes(apiFailure.requestId) || line.includes(apiFailure.traceId)) logLines.push(line);
    }
    consoleExcerpt = logLines.join('\n') + '\n';
    writeFileSync(path.join(outDir, 'erp-console-request-excerpt.log'), consoleExcerpt);
    (outDir + '/console-source.json');
    writeFileSync(path.join(outDir, 'console-source.json'), JSON.stringify({
      sourceFile: path.resolve(consoleLog), sourceSha256: sha256(readFileSync(consoleLog)), matchedLines: logLines.length,
    }, null, 2));
    assert(logLines.some((l) => l.includes(apiFailure.traceId)), 'no backend log line carries the traceId');
    assert(logLines.some((l) => l.includes(apiFailure.requestId)), 'no backend log line carries the requestId');
  } else {
    fail('--console <erp-console.log> is required for the three-way consistency assertions');
  }

  // 9. Screenshot after the error.
  const shot = await page.screenshot({ fullPage: false });
  writeFileSync(path.join(outDir, 'page-after-error.png'), shot);

  writeFileSync(path.join(outDir, 'verdict.json'), JSON.stringify({
    traceId: apiFailure.traceId,
    requestId: apiFailure.requestId,
    spanNames,
    logLines: logLines.length,
    jsOnlyClean: !jsWithKeys,
    passed: true,
  }, null, 2));
  console.log(`[r14-drill] PASS traceId=${apiFailure.traceId} requestId=${apiFailure.requestId} spans=${spanNames.length} logLines=${logLines.length}`);
} finally {
  await browser.close();
}
