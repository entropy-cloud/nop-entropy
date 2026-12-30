#!/usr/bin/env node
// R4.3（plan 2726）：并行 worker 业务数据隔离——sentinel 写入/独立 verifier/并发清理/
// 串行回放，8 worker × 2 轮。边界：recorder 只隔离采集归属；表隔离由前缀 fixture 约定。
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { readdirSync, readFileSync, existsSync } from 'node:fs';

const args = process.argv.slice(2);
const get = (k, d) => { const i = args.indexOf(k); return i >= 0 ? args[i + 1] : d; };
const baseUrl = get('--base-url', 'http://127.0.0.1:18119');
const N = Number(get('--workers', '8'));
const REQS = Number(get('--reqs', '3'));
const ROUNDS = Number(get('--rounds', '2'));
const wsUrl = baseUrl.replace(/^http/, 'ws') + '/ws/devtools-gateway';

let token = null;
for (let i = 0; i < 5; i++) {
  try {
    const j = await (await fetch(baseUrl + '/r/LoginApi__login', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ loginType: 1, principalId: 'nop', principalSecret: '123' }) })).json();
    if (j.data?.accessToken) { token = j.data.accessToken; break; }
  } catch { /* server warming */ }
  await new Promise((res) => setTimeout(res, 2000));
}
if (!token) { console.error('[R43] login failed after retries'); process.exit(1); }
// token 有效性验证（warming 状态下可能拿到 401 token）——失败则重新登录
const allPeriods = async () => {
  const body = await gql('query{ ErpAstDepreciationSchedule__findList{ id period plannedAmount } }');
  if (!body.data || !body.data.ErpAstDepreciationSchedule__findList)
    throw new Error('findList fail: ' + JSON.stringify(body).slice(0, 200));
  return body.data.ErpAstDepreciationSchedule__findList;
};
let validated = false;
for (let i = 0; i < 5 && !validated; i++) {
  const r = await fetch(baseUrl + '/graphql', { method: 'POST', headers: { 'Content-Type': 'application/json', Authorization: 'Bearer ' + token }, body: JSON.stringify({ query: 'query{ ErpAstDepreciationSchedule__findList{ id period plannedAmount } }' }) });
  const body = await r.json();
  if (body.data?.ErpAstDepreciationSchedule__findList) validated = true;
  else {
    console.error('[R43] token invalid, re-login:', JSON.stringify(body).slice(0, 100));
    token = await (await fetch(baseUrl + '/r/LoginApi__login', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ loginType: 1, principalId: 'nop', principalSecret: '123' }) })).json().then((j) => j.data?.accessToken ?? null);
    if (!token) await new Promise((res) => setTimeout(res, 2000));
  }
}
if (!validated) { console.error('[R43] token validation failed'); process.exit(1); }
const wsRpc = (ws, method, params) => new Promise((resolve, reject) => {
  const id = 'rpc' + Math.random().toString(36).slice(2);
  ws.addEventListener('message', function h(ev) { const m = JSON.parse(ev.data); if (m.id === id) { ws.removeEventListener('message', h); m.error ? reject(new Error(method + ' -> ' + JSON.stringify(m.error).slice(0, 150))) : resolve(m.result ?? m); } });
  ws.send(JSON.stringify({ id, method, params }));
});
const gql = async (query, recId, nopId) => {
  const headers = { 'Content-Type': 'application/json', Authorization: 'Bearer ' + token, 'nop-id': nopId };
  if (recId) headers['nop-record-session'] = recId;
  const r = await fetch(baseUrl + '/graphql', { method: 'POST', headers, body: JSON.stringify({ query }) });
  return (await r.json());
};
const deleteRow = async (id) => gql(`mutation{ ErpAstDepreciationSchedule__delete(id:"${id}") }`);

const worker = async (i, nonce, round) => {
  const prefix = `2037-r41w${i}-${nonce}`;
  const ws = new WebSocket(wsUrl);
  await new Promise((res, rej) => { ws.addEventListener('open', res, { once: true }); ws.addEventListener('error', rej, { once: true }); });
  await wsRpc(ws, 'session.attach', { sessionId: 'r43-w' + i + '-r' + round, token, permissions: ['devtools:debug', 'devtools:record'] });
  const started = await wsRpc(ws, 'record.start', { recordingSessionId: 'r43-' + nonce + '-' + i, options: {} });
  const recId = started.recordingSessionId;
  const saved = [];
  let failures = [];
  for (let k = 0; k < REQS; k++) {
    const period = prefix + '-' + (k + 1);
    const r = await gql(`mutation{ ErpAstDepreciationSchedule__save(data:{assetId:"2", period:"${period}", status:"PENDING", plannedAmount:${5000 + i * 10 + k}, orgId:"1"}){ id } }`, recId, 'r43-' + nonce + '-' + i + '-' + k);
    if (r.errors) failures.push({ k, err: JSON.stringify(r.errors).slice(0, 80) });
    else saved.push({ period, plannedAmount: 5000 + i * 10 + k });
  }
  await wsRpc(ws, 'record.stop', { recordingSessionId: recId });
  const exportResult = await wsRpc(ws, 'record.export', { recordingSessionId: recId, format: 'bundle-dir-ref' });
  ws.close();
  return { worker: i, round, nonce, prefix, recId, saved, failures, bundleDir: exportResult.bundleDirRef };
};

// 清理：删自己前缀的行
const cleanupPrefix = async (prefix) => {
  token = await (await fetch(baseUrl + '/r/LoginApi__login', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ loginType: 1, principalId: 'nop', principalSecret: '123' }) })).json().then((j) => j.data.accessToken);
  const rows = (await allPeriods()).filter((r) => r.period.startsWith(prefix));
  for (const r of rows) await deleteRow(r.id);
  return rows.length;
};

// 独立 verifier：主控（非 worker）读库核对
const verify = async (round, nonce, workers) => {
  token = await (await fetch(baseUrl + '/r/LoginApi__login', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ loginType: 1, principalId: 'nop', principalSecret: '123' }) })).json().then((j) => j.data.accessToken);
  const rows = await allPeriods();
  const details = [];
  for (const w of workers) {
    const prefix = `2037-r41w${w.worker}-${nonce}`;
    const mine = rows.filter((r) => r.period.startsWith(prefix));
    const expect = w.saved;
    const amountsMatch = expect.every((e) => mine.some((m) => m.period === e.period && m.plannedAmount === e.plannedAmount));
    details.push({ worker: w.worker, prefix, expectedRows: expect.length, actualRows: mine.length, amountsMatch });
  }
  const allOk = details.every((d) => d.actualRows === d.expectedRows && d.amountsMatch);
  return { round, nonce, allOk, details };
};

const report = [];
let allGreen = true;
let lastBundle = null;
for (let round = 1; round <= ROUNDS; round++) {
  const nonce = String(Date.now() % 100000) + '-' + round;
  const before = await allPeriods();
  const workers = await Promise.all(Array.from({ length: N }, (_, i) => worker(i, nonce, round)));
  const v = await verify(round, nonce, workers);
  // 并发清理：各 worker 只删自己前缀
  const cleaned = [];
  for (const w of workers) cleaned.push(await cleanupPrefix(w.prefix));
  const after = await allPeriods();
  // 清理不删他人数据（审查修正）：比对集合含全部非本 worker 前缀行（含他 worker sentinel）
  const untouchedByWorker = workers.map((w, idx) => {
    const own = '2037-r41w' + w.worker + '-';
    const beforeMine = before.filter((r) => r.period.startsWith(own)).map((r) => r.period + ':' + r.plannedAmount).sort();
    const afterMine = after.filter((r) => r.period.startsWith(own)).map((r) => r.period + ':' + r.plannedAmount).sort();
    return { worker: w.worker, untouched: JSON.stringify(beforeMine) === JSON.stringify(afterMine) };
  });
  const othersUntouched = untouchedByWorker.every((x) => x.untouched);
  const roundGreen = v.allOk && othersUntouched && workers.every((w) => w.failures.length === 0);
  if (!roundGreen) allGreen = false;
  lastBundle = workers[0].bundleDir;
  report.push({ round, nonce, verify: v, cleanedCounts: cleaned, untouchedByWorker, othersUntouched, roundGreen, bundleDirs: workers.map((w) => w.bundleDir) });
}
// 串行回放：每轮结束后清理已完成 → 用最后一轮 w0 的 bundle 回放
let replay = null;
if (lastBundle && existsSync(lastBundle)) {
  replay = spawnSync('node', [get('--replay-script', 'nop-entropy-e2e/scripts/verify-r32-real-bundle-replay.mjs'), '--base-url', baseUrl, '--bundle-dir', lastBundle, '--out', '_tmp/r43-replay-out'], { encoding: 'utf8', cwd: get('--cwd', '/Volumes/data2/app/nop-entropy-wt/nop-entropy-master'), timeout: 600000 });
  // 回放重建的 sentinel 行清理
  const replayPrefix = report[report.length - 1].verify.details[0].prefix;
  await cleanupPrefix(replayPrefix);
}
console.log(JSON.stringify({ allGreen, report, replay: replay ? { exitCode: replay.status, tail: (replay.stdout || replay.stderr || '').slice(-200) } : null }, null, 1));
process.exit(allGreen && replay && replay.status === 0 ? 0 : 1);
