#!/usr/bin/env node
// R4.1 Phase 2（plan 2724）：跨用户冒用 + 无录制头场景。
// w0=nop 录制会话；w1=r41x（另一用户）以 w0 的 recordingSessionId 发 HTTP 请求（预期：
// 业务成功但静默不入包——HttpServerFilter owner 不匹配返回 null）+ 无录制头请求（预期
// 同样不入包）；断言 w0 bundle 内无 w1 的 nop-id。
import path from 'node:path';
import { readdirSync, readFileSync, existsSync } from 'node:fs';

const args = process.argv.slice(2);
const get = (k, d) => { const i = args.indexOf(k); return i >= 0 ? args[i + 1] : d; };
const baseUrl = get('--base-url', 'http://127.0.0.1:18119');
const wsUrl = baseUrl.replace(/^http/, 'ws') + '/ws/devtools-gateway';

const login = async (user, pass) => {
  const r = await fetch(baseUrl + '/r/LoginApi__login', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ loginType: 1, principalId: user, principalSecret: pass }) });
  const j = await r.json();
  if (!j.data?.accessToken) throw new Error('login fail ' + user + ': ' + j.code);
  return j.data.accessToken;
};
const wsRpc = (ws, method, params) => new Promise((resolve, reject) => {
  const id = 'rpc' + Math.random().toString(36).slice(2);
  const onMsg = (ev) => { const m = JSON.parse(ev.data); if (m.id === id) { ws.removeEventListener('message', onMsg); m.error ? reject(new Error(method + ' -> ' + JSON.stringify(m.error).slice(0, 200))) : resolve(m.result ?? m); } };
  ws.addEventListener('message', onMsg);
  ws.send(JSON.stringify({ id, method, params }));
});
const gql = async (token, query, recId, nopId) => {
  const headers = { 'Content-Type': 'application/json', Authorization: 'Bearer ' + token, 'nop-id': nopId };
  if (recId) headers['nop-record-session'] = recId;
  const r = await fetch(baseUrl + '/graphql', { method: 'POST', headers, body: JSON.stringify({ query }) });
  return { httpStatus: r.status, body: await r.json() };
};

// 审查修订：w0 = r41x（无 devtools:record:cross-user 权限位）→ 其会话 fail-closed；
// 冒用方 = nop（另一用户，HTTP 头声明 w0 的会话）。
const nopToken = await login('nop', '123');
const xToken = await login('r41x', 'R41x!pass9');
const ownerToken = nopToken; // 会话属主：nop（显式关闭 allowCrossUser）
const claimToken = xToken; // 冒用方：r41x（另一用户）

const ws = new WebSocket(wsUrl);
await new Promise((res, rej) => { ws.addEventListener('open', res, { once: true }); ws.addEventListener('error', rej, { once: true }); });
await wsRpc(ws, 'session.attach', { sessionId: 'r41-p2-w0', token: nopToken, permissions: ['devtools:debug', 'devtools:record'] });
const started = await wsRpc(ws, 'record.start', { recordingSessionId: 'r41-p2-' + Date.now(), options: { allowCrossUser: false } });
const recId = started.recordingSessionId;
console.log('w0 recordingSessionId:', recId);

const saveQuery = (period, amt) => `mutation{ ErpAstDepreciationSchedule__save(data:{assetId:"2", period:"${period}", status:"PENDING", plannedAmount:${amt}, orgId:"1"}){ id } }`;
const r0 = await gql(nopToken, saveQuery('2031-01-01', 5000), recId, 'r41-p2-w0-1');
const rCross = await gql(claimToken, saveQuery('2031-01-02', 6000), recId, 'r41-p2-x1-crossuser');
const rNoHeader = await gql(xToken, saveQuery('2031-01-03', 7000), null, 'r41-p2-x2-noheader');
await wsRpc(ws, 'record.stop', { recordingSessionId: recId });
const exportResult = await wsRpc(ws, 'record.export', { recordingSessionId: recId, format: 'bundle-dir-ref' });
ws.close();

const bundleDir = exportResult.bundleDirRef;
let foreignFound = [];
let steps = 0;
if (bundleDir && existsSync(bundleDir)) {
  const stepsDir = path.join(bundleDir, 'backend', 'steps');
  if (existsSync(stepsDir)) {
    const files = readdirSync(stepsDir).filter((f) => f.endsWith('.request.json5'));
    steps = files.length;
    for (const f of files) {
      const txt = readFileSync(path.join(stepsDir, f), 'utf8');
      if (txt.includes('r41-p2-x1-crossuser') || txt.includes('r41-p2-x2-noheader')) foreignFound.push(f);
    }
  }
}
const verdict = {
  w0BusinessOk: !r0.body.errors,
  crossUserBusinessOk: !rCross.body.errors && rCross.httpStatus === 200,
  noHeaderBusinessOk: !rNoHeader.body.errors && rNoHeader.httpStatus === 200,
  bundleSteps: steps,
  foreignEntries: foreignFound,
  isolationProven: foreignFound.length === 0,
};
console.log(JSON.stringify({ recId, bundleDir, verdict, responses: { w0: r0.httpStatus, cross: rCross.httpStatus, noHeader: rNoHeader.httpStatus } }, null, 1));
process.exit(verdict.isolationProven && verdict.w0BusinessOk && verdict.crossUserBusinessOk ? 0 : 1);
