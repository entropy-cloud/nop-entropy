#!/usr/bin/env node
// R5.2（plan 2728）：真实 Quarkus HTTP 宿主 http-raw 捕获证明。
// 用法：node r52-http-raw-driver.mjs --mode capture|off --base-url ...
import { readdirSync, readFileSync, existsSync } from 'node:fs';
const args = process.argv.slice(2);
const get = (k, d) => { const i = args.indexOf(k); return i >= 0 ? args[i + 1] : d; };
const baseUrl = get('--base-url', 'http://127.0.0.1:18119');
const mode = get('--mode', 'capture');
const wsUrl = baseUrl.replace(/^http/, 'ws') + '/ws/devtools-gateway';
let token = null;
for (let i = 0; i < 5 && !token; i++) {
  try { token = (await (await fetch(baseUrl + '/r/LoginApi__login', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ loginType: 1, principalId: 'nop', principalSecret: '123' }) })).json()).data?.accessToken ?? null; } catch { /* warming */ }
  if (!token) await new Promise((res) => setTimeout(res, 2000));
}
if (!token) { console.error('[R52] login failed'); process.exit(1); }
const ws = new WebSocket(wsUrl);
await new Promise((res, rej) => { ws.addEventListener('open', res, { once: true }); ws.addEventListener('error', rej, { once: true }); });
const rpc = (method, params) => new Promise((resolve) => { const id = 'x' + Math.random().toString(36).slice(2); const to = setTimeout(() => resolve({ __timeout: true }), 10000); function h(ev) { const m = JSON.parse(ev.data); if (m.id === id) { clearTimeout(to); ws.removeEventListener('message', h); resolve(m); } } ws.addEventListener('message', h); ws.send(JSON.stringify({ id, method, params })); });
await rpc('session.attach', { sessionId: 'r52-' + mode, token, permissions: ['devtools:debug', 'devtools:record'] });
const s = await rpc('record.start', { recordingSessionId: 'r52-' + mode + '-rec', options: {} });
if (!s.result) { console.error('[R52] start failed', JSON.stringify(s).slice(0, 120)); process.exit(1); }
const recId = s.result.recordingSessionId;
// 已认证非 graphql 业务 REST JSON POST（/r/ biz 端点，带 Bearer）
const body = JSON.stringify({ limit: 5 });
const bizRes = await fetch(baseUrl + '/r/ErpAstDepreciationSchedule__findList', { method: 'POST', headers: { 'Content-Type': 'application/json', Authorization: 'Bearer ' + token, 'nop-record-session': recId, 'nop-id': 'r52-' + mode + '-raw' }, body });
const bizOk = bizRes.ok;
const bizText = (await bizRes.text()).slice(0, 80);
// >64KB 体（仅 capture 模式测 truncated）
let truncRes = null;
if (mode === 'capture') {
  const bigBody = JSON.stringify({ limit: 5, padding: 'Y'.repeat(70000) });
  const r = await fetch(baseUrl + '/r/ErpAstDepreciationSchedule__findList', { method: 'POST', headers: { 'Content-Type': 'application/json', Authorization: 'Bearer ' + token, 'nop-record-session': recId, 'nop-id': 'r52-' + mode + '-big' }, body: bigBody });
  truncRes = { httpStatus: r.status };
}
await rpc('record.stop', { recordingSessionId: recId });
const ex = await rpc('record.export', { recordingSessionId: recId, format: 'bundle-dir-ref' });
ws.close();
const bundleDir = ex.result?.bundleDirRef;
let rawEntries = [], hasBody = false, hasTruncated = false;
if (bundleDir && existsSync(bundleDir + '/backend/steps')) {
  for (const f of readdirSync(bundleDir + '/backend/steps')) {
    const txt = readFileSync(bundleDir + '/backend/steps/' + f, 'utf8');
    if (/http-raw|HTTP_RAW|findList/.test(f) || txt.includes('"http-raw"')) {
      if (txt.includes('findList')) { rawEntries.push(f); if (txt.includes('"body"') && txt.includes('limit')) hasBody = true; if (/http-raw-body-truncated/.test(txt)) hasTruncated = true; }
    }
  }
}
const out = { mode, bizOk, bizSnippet: bizText, bundleDir, rawEntryFiles: rawEntries, requestBodyInBundle: hasBody, truncatedSeen: hasTruncated };
out.pass = mode === 'capture' ? (bizOk && hasBody) : (bizOk && !hasBody && rawEntries.length > 0);
console.log(JSON.stringify(out, null, 1));
process.exit(out.pass ? 0 : 1);
