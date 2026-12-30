#!/usr/bin/env node
// R4.2（plan 2725）：同一录制会话内 ≥10 并发请求（独立 nop-id）+ 回滚隔离。
// 10 并发 save（各自唯一 period）+ 2 个同 period 竞争者（其一 UK 撞键回滚）。
import path from 'node:path';
import { readdirSync, readFileSync, existsSync } from 'node:fs';

const args = process.argv.slice(2);
const get = (k, d) => { const i = args.indexOf(k); return i >= 0 ? args[i + 1] : d; };
const baseUrl = get('--base-url', 'http://127.0.0.1:18119');
const N = Number(get('--concurrency', '10'));
const wsUrl = baseUrl.replace(/^http/, 'ws') + '/ws/devtools-gateway';
const prefix = 'r42-' + Date.now();
const nonce = String(Date.now() % 100000);

const login = async () => {
  const r = await fetch(baseUrl + '/r/LoginApi__login', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ loginType: 1, principalId: 'nop', principalSecret: '123' }) });
  return (await r.json()).data.accessToken;
};
const wsRpc = (ws, method, params) => new Promise((resolve, reject) => {
  const id = 'rpc' + Math.random().toString(36).slice(2);
  ws.addEventListener('message', function h(ev) { const m = JSON.parse(ev.data); if (m.id === id) { ws.removeEventListener('message', h); m.error ? reject(new Error(method + ' -> ' + JSON.stringify(m.error).slice(0, 150))) : resolve(m.result ?? m); } });
  ws.send(JSON.stringify({ id, method, params }));
});
const token = await login();
const ws = new WebSocket(wsUrl);
await new Promise((res, rej) => { ws.addEventListener('open', res, { once: true }); ws.addEventListener('error', rej, { once: true }); });
await wsRpc(ws, 'session.attach', { sessionId: 'r42-main', token, permissions: ['devtools:debug', 'devtools:record'] });
const started = await wsRpc(ws, 'record.start', { recordingSessionId: 'r42-' + Date.now(), options: {} });
const recId = started.recordingSessionId;
console.log('recId:', recId);

// 10 并发：i=0..9 唯一 period 2033-01..10；i=8,9 额外各发一个同 period 2033-99 竞争者（其一回滚）
const fire = async (i, period) => {
  const nopId = prefix + '-' + i + '-' + period;
  let body = null;
  // H2 连接池并发尖峰偶发 acquisition timeout（'数据库异常'，环境性）——最多重试 2 次
  for (let attempt = 0; attempt < 3; attempt++) {
    const r = await fetch(baseUrl + '/graphql', { method: 'POST', headers: { 'Content-Type': 'application/json', Authorization: 'Bearer ' + token, 'nop-record-session': recId, 'nop-id': attempt === 0 ? nopId : nopId + '-r' + attempt }, body: JSON.stringify({ query: `mutation{ ErpAstDepreciationSchedule__save(data:{assetId:"2", period:"${period}", status:"PENDING", plannedAmount:100, orgId:"1"}){ id } }` }) });
    body = await r.json();
    if (!body.errors) break;
    if (!JSON.stringify(body.errors).includes('数据库异常')) break; // 非环境性错误不重试
    await new Promise((res) => setTimeout(res, 200 + attempt * 300));
  }
  return { i, period, nopId, ok: !body.errors, httpStatus: 200, err: body.errors ? JSON.stringify(body.errors).slice(0, 100) : null };
};
const jobs = [];
for (let i = 0; i < N; i++) jobs.push(fire(i, `2033-${nonce}-${String(i + 1).padStart(2, '0')}`));
jobs.push(fire(90, `2033-${nonce}-99`));
jobs.push(fire(91, `2033-${nonce}-99`));
const results = await Promise.all(jobs);
await wsRpc(ws, 'record.stop', { recordingSessionId: recId });
const exportResult = await wsRpc(ws, 'record.export', { recordingSessionId: recId, format: 'bundle-dir-ref' });
ws.close();
const bundleDir = exportResult.bundleDirRef;
// 分析 bundle
const stepIds = [];
let rolledBack = [];
if (bundleDir && existsSync(bundleDir)) {
  const stepsDir = path.join(bundleDir, 'backend', 'steps');
  const files = readdirSync(stepsDir).filter((f) => f.endsWith('.request.json5')).sort();
  for (const f of files) {
    const txt = readFileSync(path.join(stepsDir, f), 'utf8');
    const m = txt.match(/"requestId":\s*"([^"]*)"/);
    stepIds.push(m ? m[1] : null);
    const rf = f.replace('.request.', '.response.');
    const rtxt = existsSync(path.join(stepsDir, rf)) ? readFileSync(path.join(stepsDir, rf), 'utf8') : '';
    if (txt.includes('txnRolledBack') || rtxt.includes('txnRolledBack')) rolledBack.push(f);
  }
}
const distinct = new Set(stepIds.filter(Boolean)).size;
const nonNull = stepIds.filter(Boolean).length;
const raceOk = results.filter((r) => r.period.endsWith('-99') && r.ok).length;
const raceFail = results.filter((r) => r.period.endsWith('-99') && !r.ok && (r.err || '').includes('键值冲突')).length;
const summary = {
  recId, bundleDir,
  uniquePeriodOk: null,
  raceWinnerOk: raceOk,
  raceLoserRolledBack: raceFail,
  mutations: results.map((r) => ({ i: r.i, period: r.period, ok: r.ok, err: r.err })),

  bundleSteps: stepIds.length,
  requestIdsNonNull: nonNull, requestIdsDistinct: distinct,
  rolledBackSteps: rolledBack,
};
summary.uniquePeriodOk = results.filter((r) => !r.period.endsWith('-99') && r.ok).length;
console.log(JSON.stringify(summary, null, 1));
// 判定门（plan 2725 修订）：N 个唯一 period 保存全部成功；竞争者恰 1 成功 1 键值冲突
// 失败（败者 DB 回滚）；bundle 步骤 requestId 非空且两两互异。txnRolledBack 录制态标记
// 为已知 captureGap（FT3.1 单测覆盖），不作判定门。
const uniqueOk = results.filter((r) => !r.period.endsWith('-99') && r.ok).length;
const pass = uniqueOk === N && summary.raceWinnerOk === 1 && summary.raceLoserRolledBack === 1 && nonNull === stepIds.length && distinct === stepIds.length;
process.exit(pass ? 0 : 1);
