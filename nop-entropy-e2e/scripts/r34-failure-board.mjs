#!/usr/bin/env node
// R3.4（nop-entropy plan 2723）：失败看板——读 flux run 记录，输出失败 run + 失败请求
// 关联条目 + trace/录制直达命令。用法：node r34-failure-board.mjs --runs-dir <dir> [--limit 20]
import { readdirSync, readFileSync, statSync } from 'node:fs';
import path from 'node:path';

const args = process.argv.slice(2);
const get = (k, d) => { const i = args.indexOf(k); return i >= 0 ? args[i + 1] : d; };
const runsDir = get('--runs-dir', '/Volumes/data2/app/nop-app-erp/_tmp/flux-runs');
const limit = Number(get('--limit', '20'));
const baseUrl = get('--base-url', 'http://127.0.0.1:18119');

const boards = [];
for (const dir of readdirSync(runsDir)) {
  const full = path.join(runsDir, dir);
  try {
    if (!statSync(full).isDirectory()) continue;
    const rec = JSON.parse(readFileSync(path.join(full, 'results.json'), 'utf8'));
    for (const r of rec.results || []) {
      if (r.status === 'passed') continue;
      const te = r.diagnostics?.traceEvidence ?? {};
      const fr = te.failureRequest;
      const item = {
        runId: rec.runId, spec: r.spec, status: r.status,
        entries: te.entries?.length ?? 0,
        failureRequest: fr ? { op: fr.op, traceId: fr.traceId, interactionId: fr.interactionId, status: fr.status } : null,
        unavailableReason: te.unavailableReason ?? (fr ? null : 'no-request-correlation'),
        recordingSessionId: te.recordingSessionId ?? r.diagnostics?.sessionId ?? null,
      };
      item.drill = [];
      if (fr?.traceId) item.drill.push(`curl -X POST ${baseUrl}/graphql -d '{"query":"query{ DevTrace__getTrace(traceId:\\"${fr.traceId}\\") }"}'`);
      if (item.recordingSessionId) item.drill.push(`recording session ${item.recordingSessionId}（时间轴：recorder 会话/bundle 目录）`);
      if (!fr && !item.drill.length) item.drill.push(`不可用：${item.unavailableReason}`);
      boards.push(item);
    }
  } catch { /* skip non-run dirs */ }
}
boards.sort((a, b) => a.runId < b.runId ? 1 : -1);
console.log(JSON.stringify({ failedRuns: boards.slice(0, limit), total: boards.length }, null, 1));
