#!/usr/bin/env node
// R4.1（nop-entropy plan 2724）：多录制会话并发隔离驱动。
// N worker 各自独立 WS 连接 → session.attach → record.start（服务端返回 recordingSessionId）
// → 业务 GraphQL（HTTP，带 nop-record-session/nop-id 头）→ record.stop/record.export。
// 用法：node r41-concurrent-driver.mjs --base-url http://127.0.0.1:18119 [--workers 8] [--reqs 3]
import path from 'node:path';
import { readdirSync, readFileSync, existsSync } from 'node:fs';

const args = process.argv.slice(2);
const get = (k, d) => { const i = args.indexOf(k); return i >= 0 ? args[i + 1] : d; };
const baseUrl = get('--base-url', 'http://127.0.0.1:18119');
const N = Number(get('--workers', '8'));
const ROUNDS = Number(get('--rounds', '2'));
const REQS = Number(get('--reqs', '3'));
const wsUrl = baseUrl.replace(/^http/, 'ws') + '/ws/devtools-gateway';

const login = async () => {
  const r = await fetch(baseUrl + '/r/LoginApi__login', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ loginType: 1, principalId: 'nop', principalSecret: '123' }) });
  return (await r.json()).data.accessToken;
};

const wsRpc = (ws, method, params) => new Promise((resolve, reject) => {
  const id = 'rpc' + Math.random().toString(36).slice(2);
  const onMsg = (ev) => {
    const msg = JSON.parse(ev.data);
    if (msg.id === id) { ws.removeEventListener('message', onMsg); msg.error ? reject(new Error(JSON.stringify(msg.error))) : resolve(msg.result ?? msg); }
  };
  ws.addEventListener('message', onMsg);
  ws.send(JSON.stringify({ id, method, params }));
});

const worker = async (i, token, nonce) => {
  let recId = null;
  const entries = [];
  const prefix = '2037-r41w' + i + '-' + nonce;
  try {
  const ws = new WebSocket(wsUrl);
  await new Promise((res, rej) => { ws.addEventListener('open', res, { once: true }); ws.addEventListener('error', rej, { once: true }); });
  await wsRpc(ws, 'session.attach', { sessionId: 'r41-worker-' + i, token, permissions: ['devtools:debug', 'devtools:record'] });
  const started = await wsRpc(ws, 'record.start', { recordingSessionId: 'r41-req-' + i + '-' + Date.now(), options: {} });
  const recId = started.recordingSessionId;
  const entries = [];
  for (let k = 0; k < REQS; k++) {
    const nopId = 'r41-' + i + '-' + k + '-' + Date.now();
    const r = await fetch(baseUrl + '/graphql', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Authorization: 'Bearer ' + token, 'nop-record-session': recId, 'nop-id': nopId },
      body: JSON.stringify({ query: `mutation{ ErpAstDepreciationSchedule__save(data:{assetId:"2", period:"2030-${String((i % 12) + 1).padStart(2, '0')}-${String(k + 1).padStart(2, '0')}", status:"PENDING", plannedAmount:${1000 + i}, orgId:"1"}){ id } }` }),
    });
    let body = await r.json();
    // H2 连接池并发尖峰偶发 acquisition timeout（环境性）——重试一次
    if (body.errors && JSON.stringify(body.errors).includes('数据库异常')) {
      await new Promise((res) => setTimeout(res, 300 + Math.floor(Math.random() * 400)));
      const r2 = await fetch(baseUrl + '/graphql', { method: 'POST', headers: { 'Content-Type': 'application/json', Authorization: 'Bearer ' + token, 'nop-record-session': recId, 'nop-id': nopId + '-retry' }, body: JSON.stringify({ query: `mutation{ ErpAstDepreciationSchedule__save(data:{assetId:"2", period:"2030-${String((i % 12) + 1).padStart(2, '0')}-${String(k + 1).padStart(2, '0')}", status:"PENDING", plannedAmount:${1000 + i}, orgId:"1"}){ id } }` }) });
      body = await r2.json();
    }
    entries.push({ nopId, httpStatus: r.status, ok: !body.errors, err: body.errors ? JSON.stringify(body.errors).slice(0, 120) : null });
  }
  await wsRpc(ws, 'record.stop', { recordingSessionId: recId });
  let exportResult = null;
  try { exportResult = await wsRpc(ws, 'record.export', { recordingSessionId: recId, format: 'bundle-dir-ref' }); } catch (e) { exportResult = { error: e.message }; }
    ws.close();
    return { worker: i, recId, entries, exportResult };
  } catch (e) {
    try { ws.close(); } catch {}
    return { worker: i, recId, entries, exportResult: null, error: e.message.slice(0, 200) };
  }
};

const token = await login();
const results = await Promise.all(Array.from({ length: N }, (_, i) => worker(i, token)));
// 归属断言：各 bundle 目录（exportDirRef 形态）只含本会话条目
const assertions = results.map((r) => {
  let bundleDir = null, steps = 0, foreign = 'n/a';
  try {
    const ref = r.exportResult;
    bundleDir = ref?.bundleDirRef ?? ref?.bundleDir ?? ref?.data?.bundleDir ?? null;
    if (bundleDir && existsSync(bundleDir)) {
      const stepsDir = path.join(bundleDir, 'backend', 'steps');
      if (existsSync(stepsDir)) {
        steps = readdirSync(stepsDir).filter((f) => f.endsWith('.request.json5')).length;
        // 每步 request 头里应带本会话 recId
        let foreignCount = 0;
        for (const f of readdirSync(stepsDir).filter((f) => f.endsWith('.request.json5'))) {
          const txt = readFileSync(path.join(stepsDir, f), 'utf8');
          if (!txt.includes(r.recId)) foreignCount++;
        }
        foreign = foreignCount;
      }
    }
  } catch (e) { foreign = 'check-error: ' + e.message; }
  return { worker: r.worker, recId: r.recId, allOk: r.entries.every((e) => e.ok), bundleDir, steps, foreignEntries: foreign };
});
console.log(JSON.stringify({ workers: N, reqsPerWorker: REQS, results, assertions }, null, 1));
const failed = assertions.filter((a) => a.foreignEntries !== 0 || !a.allOk);
process.exit(failed.length ? 1 : 0);
