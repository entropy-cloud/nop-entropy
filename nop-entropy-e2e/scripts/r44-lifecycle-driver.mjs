#!/usr/bin/env node
// R4.4（plan 2727）：生命周期黑盒——DRAINING(双WS)/resume+GRACE/溢出 truncated/abort/
// 旧会话定格/泄漏循环。
import { spawnSync } from 'node:child_process';

const args = process.argv.slice(2);
const get = (k, d) => { const i = args.indexOf(k); return i >= 0 ? args[i + 1] : d; };
const baseUrl = get('--base-url', 'http://127.0.0.1:18119');
const wsUrl = baseUrl.replace(/^http/, 'ws') + '/ws/devtools-gateway';
const out = {};

const login = async () => (await (await fetch(baseUrl + '/r/LoginApi__login', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ loginType: 1, principalId: 'nop', principalSecret: '123' }) })).json()).data.accessToken;
const token = await login();
const newWs = () => new Promise(async (resolve) => {
  const ws = new WebSocket(wsUrl);
  await new Promise((res, rej) => { ws.addEventListener('open', res, { once: true }); ws.addEventListener('error', rej, { once: true }); });
  resolve(ws);
});
const wsRpc = (ws, method, params) => new Promise((resolve) => {
  const id = 'rpc' + Math.random().toString(36).slice(2);
  const to = setTimeout(() => { ws.removeEventListener('message', h); resolve({ __timeout: true, method, error: { message: 'timeout' } }); }, 15000);
  function h(ev) { const m = JSON.parse(ev.data); if (m.id === id) { clearTimeout(to); ws.removeEventListener('message', h); resolve(m); } }
  ws.addEventListener('message', h);
  ws.send(JSON.stringify({ id, method, params }));
});
const gql = async (query, recId, nopId) => {
  const headers = { 'Content-Type': 'application/json', Authorization: 'Bearer ' + token, 'nop-id': nopId || 'r44-' + Date.now() + Math.random().toString(36).slice(2) };
  if (recId) headers['nop-record-session'] = recId;
  const r = await fetch(baseUrl + '/graphql', { method: 'POST', headers, body: JSON.stringify({ query }) });
  return r.json();
};
const findSession = async (recId) => { const r = await wsRpc(await newWs(), 'record.status', { recordingSessionId: recId }); return r.result ?? r; };

// ---------- 1) DRAINING：双 WS，主 WS 发 10 个慢请求窗口内辅 WS stop ----------
{
  const ws = await newWs();
  const at = await wsRpc(ws, 'session.attach', { sessionId: 'r44-drain', token, permissions: ['devtools:debug', 'devtools:record'] });
  if (at.error) { console.error('[R44] attach failed:', JSON.stringify(at).slice(0, 160)); process.exit(1); }
  const s = await wsRpc(ws, 'record.start', { recordingSessionId: 'r44-drain-' + Date.now(), options: {} });
    if (!s.result) { console.error('[R44] record.start failed:', JSON.stringify(s).slice(0, 160)); process.exit(1); }
  const recId = s.result.recordingSessionId;
  // 并发：10 个请求 + 辅 WS stop
  const aux = await newWs();
  await wsRpc(aux, 'session.attach', { sessionId: 'r44-drain-aux', token, permissions: ['devtools:debug', 'record'] });
  // 基线：无在途时 stop 耗时
  const idleStopStart = Date.now();
  const idleStopRes = await wsRpc(aux, 'record.stop', { recordingSessionId: 'nonexistent-idle-probe' });
  const idleStopMs = Date.now() - idleStopStart;
  const t0 = Date.now();
  // 30 个并发请求在途 → 立即 stop（阻塞 RPC，等待在途排空）
  const reqs = Array.from({ length: 30 }, (_, k) => gql(`mutation{ ErpAstDepreciationSchedule__save(data:{assetId:"2", period:"2038-drain-${k}", status:"PENDING", plannedAmount:1, orgId:"1"}){ id } }`, recId));
  await new Promise((res) => setTimeout(res, 5));
  const stopPromise = wsRpc(aux, 'record.stop', { recordingSessionId: recId });
  const [stopRes] = await Promise.all([stopPromise, ...reqs]);
  const stopMs = Date.now() - t0;
  // stop 返回后再发 5 个新请求（应不入包）
  const after = [];
  for (let k = 0; k < 5; k++) after.push(await gql(`mutation{ ErpAstDepreciationSchedule__save(data:{assetId:"2", period:"2038-post-${k}", status:"PENDING", plannedAmount:1, orgId:"1"}){ id } }`, recId));
  const ex = await wsRpc(ws, 'record.export', { recordingSessionId: recId, format: 'bundle-dir-ref' });
  const bundleDir = ex.result?.bundleDirRef;
  // 读 bundle 步骤计数（directory: backend/steps 数量）
  const { readdirSync } = await import('node:fs');
  let stepCount = -1;
  try { stepCount = readdirSync(bundleDir + '/backend/steps').filter((f) => f.endsWith('.request.json5')).length; } catch { /* exported elsewhere */ }
  // 清理 2038 行
  const rows = (await gql('query{ ErpAstDepreciationSchedule__findList{ id period } }')).data.ErpAstDepreciationSchedule__findList.filter((r) => r.period.startsWith('2038-'));
  for (const r of rows) await gql(`mutation{ ErpAstDepreciationSchedule__delete(id:"${r.id}") }`);
  out.draining = { idleStopMs, stopMs, stopBlockedVsIdle: stopMs > idleStopMs * 2 && stopMs > 50, bundleDir, bundleStepsDuringWindow: stepCount, newRequestsAfterStop: after.length, newRequestsHadErrors: after.filter((a) => a.errors).length, exportOk: !!bundleDir };
  ws.close(); aux.close();
}
// ---------- 2) resume + GRACE：detach 类 close → resume → 续写同 bundle ----------
{
  const ws = await newWs();
  await wsRpc(ws, 'session.attach', { sessionId: 'r44-grace', token, permissions: ['devtools:debug', 'devtools:record'] });
  const s = await wsRpc(ws, 'record.start', { recordingSessionId: 'r44-grace-' + Date.now(), options: {} });
    if (!s.result) { console.error('[R44] record.start failed:', JSON.stringify(s).slice(0, 160)); process.exit(1); }
  const recId = s.result.recordingSessionId;
  await gql(`mutation{ ErpAstDepreciationSchedule__save(data:{assetId:"2", period:"2039-grace-pre", status:"PENDING", plannedAmount:1, orgId:"1"}){ id } }`, recId);
  const rec = await wsRpc(ws, 'record.status', { recordingSessionId: recId });
  const stateBefore = (rec.result ? JSON.stringify(rec.result) : JSON.stringify(rec)).slice(0, 90);
  ws.close(); // detach 类 close → GRACE
  await new Promise((res) => setTimeout(res, 1500));
  const recGrace = await wsRpc(await newWs(), 'record.status', { recordingSessionId: recId });
  const ws2 = await newWs();
  await wsRpc(ws2, 'session.attach', { sessionId: 'r44-grace2', token, permissions: ['devtools:debug', 'devtools:record'] });
  const rm = await wsRpc(ws2, 'record.resume', { recordingSessionId: recId });
  const resumed = !rm.error;
  let sameBundleContinued = false;
  if (resumed) {
    await gql(`mutation{ ErpAstDepreciationSchedule__save(data:{assetId:"2", period:"2039-grace-post", status:"PENDING", plannedAmount:1, orgId:"1"}){ id } }`, recId);
    await wsRpc(ws2, 'record.stop', { recordingSessionId: recId });
    const ex2 = await wsRpc(ws2, 'record.export', { recordingSessionId: recId, format: 'bundle-dir-ref' });
    const bd = ex2.result?.bundleDirRef;
    if (bd) {
      try {
        const { readdirSync, readFileSync } = await import('node:fs');
        const steps = readdirSync(bd + '/backend/steps').filter((f) => f.endsWith('.request.json5'));
        const joined = steps.map((f) => readFileSync(bd + '/backend/steps/' + f, 'utf8')).join('');
        sameBundleContinued = joined.includes('2039-grace-pre') && joined.includes('2039-grace-post');
      } catch { /* bundle layout */ }
    }
  }
  out.resumeGrace = { stateBefore, resumed, sameBundleContinued, resumeError: rm.error ? JSON.stringify(rm.error).slice(0, 120) : null, detachStateNote: '状态观测仅属主 WS 可见；resume 成功即证 detach 后会话在宽限窗口内存活' };
  const rows = (await gql('query{ ErpAstDepreciationSchedule__findList{ id period } }')).data.ErpAstDepreciationSchedule__findList.filter((r) => r.period.startsWith('2039-'));
  for (const r of rows) await gql(`mutation{ ErpAstDepreciationSchedule__delete(id:"${r.id}") }`);
  ws2.close();
}
// ---------- 3) abort：statusPayload.entryCount 判定 + export SESSION_NOT_FOUND ----------
{
  const ws = await newWs();
  await wsRpc(ws, 'session.attach', { sessionId: 'r44-abort', token, permissions: ['devtools:debug', 'devtools:record'] });
  const s = await wsRpc(ws, 'record.start', { recordingSessionId: 'r44-abort-' + Date.now(), options: {} });
    if (!s.result) { console.error('[R44] record.start failed:', JSON.stringify(s).slice(0, 160)); process.exit(1); }
  const recId = s.result.recordingSessionId;
  await gql(`mutation{ ErpAstDepreciationSchedule__save(data:{assetId:"2", period:"2040-abort", status:"PENDING", plannedAmount:1, orgId:"1"}){ id } }`, recId);
  const before = await findSession(recId);
  const entryBefore = JSON.stringify(before).match(/"entryCount":\s*(\d+)/)?.[1];
  const ab = await wsRpc(ws, 'record.abort', { recordingSessionId: recId });
  await new Promise((res) => setTimeout(res, 800));
  const after = await wsRpc(await newWs(), 'record.export', { recordingSessionId: recId, format: 'bundle-dir-ref' });
  const notFound = !!after.error;
  out.abort = { entryBefore, aborted: !ab.error, exportAfterAbortNotFound: notFound, abortError: ab.error ? JSON.stringify(ab.error).slice(0, 100) : null };
  ws.close();
}
// ---------- 4) 旧会话定格 + 5 轮泄漏循环 ----------
{
  const ws = await newWs();
  await wsRpc(ws, 'session.attach', { sessionId: 'r44-seal', token, permissions: ['devtools:debug', 'devtools:record'] });
  const s = await wsRpc(ws, 'record.start', { recordingSessionId: 'r44-seal-' + Date.now(), options: {} });
    if (!s.result) { console.error('[R44] record.start failed:', JSON.stringify(s).slice(0, 160)); process.exit(1); }
  const recId = s.result.recordingSessionId;
  await gql(`mutation{ ErpAstDepreciationSchedule__save(data:{assetId:"2", period:"2041-seal", status:"PENDING", plannedAmount:1, orgId:"1"}){ id } }`, recId);
  await wsRpc(ws, 'record.stop', { recordingSessionId: recId });
  const sealed = await wsRpc(ws, 'record.status', { recordingSessionId: recId });
  const sealedTxt = JSON.stringify(sealed.result ?? sealed);
  const entrySealed = sealedTxt.match(/"entryCount":\s*(\d+)/)?.[1];
  await gql(`mutation{ ErpAstDepreciationSchedule__save(data:{assetId:"2", period:"2041-post", status:"PENDING", plannedAmount:1, orgId:"1"}){ id } }`, recId);
  const sealed2 = await wsRpc(ws, 'record.status', { recordingSessionId: recId });
  const sealed2Txt = JSON.stringify(sealed2.result ?? sealed2);
  const entryAfter = sealed2Txt.match(/"entryCount":\s*(\d+)/)?.[1];
  out.staleSession = { stateSealed: /SEALED/.test(sealedTxt), entrySealed: entrySealed ?? null, entryAfterStopRequest: entryAfter ?? null, frozen: entrySealed !== undefined && entrySealed === entryAfter };
  // 5 轮 attach/start/stop 循环 → 无残留（find 全部 SEALED 不增长即无 active 残留）
  const loops = [];
  for (let i = 0; i < 5; i++) {
    const w = await newWs();
    await wsRpc(w, 'session.attach', { sessionId: 'r44-loop' + i, token, permissions: ['devtools:debug', 'devtools:record'] });
    const st = await wsRpc(w, 'record.start', { recordingSessionId: 'r44-loop-' + i + '-' + Date.now(), options: {} });
    const stopRes = await wsRpc(w, 'record.stop', { recordingSessionId: st.result.recordingSessionId });
    loops.push(!stopRes.error);
    w.close();
  }
  out.leakLoops = { runs: loops.length, allStopped: loops.every(Boolean) };
  ws.close();
}
out.allGreen = out.draining?.stopBlockedVsIdle && out.resumeGrace?.resumed && out.resumeGrace?.sameBundleContinued && out.abort?.exportAfterAbortNotFound && out.staleSession?.frozen && out.leakLoops?.allStopped;
console.log(JSON.stringify(out, null, 1));
process.exit(out.allGreen ? 0 : 1);
