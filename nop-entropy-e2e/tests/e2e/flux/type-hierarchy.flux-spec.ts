/**
 * Migration of packages/nop-code-e2e/tests/type-hierarchy.spec.ts to flux-test
 * (roadmap W4). RPC cases over Node fetch + browser open case via ft.
 *
 * Requires: backend via scripts/e2e-server.sh code start (override BASE_URL).
 */
import { baseUrl, safeEvaluate, safeGoto, settle, BASE_URL, FtLike, login, loginRpc, rpc, retryEvalTrue, sleep } from './_shared';

const INDEX_ID = 'nop-code-e2e';

async function ensureIndexPrepared(token: string): Promise<void> {
  const existing = await rpc<{ total: number }>(
    BASE_URL,
    'NopCodeSymbol__searchSymbols',
    { indexId: INDEX_ID, offset: 0, limit: 1 },
    token,
  );
  if (existing.ok && (existing.data?.total ?? 0) > 0) return;

  const build = await rpc(
    BASE_URL,
    'NopCodeIndex__triggerFullIndex',
    {
      indexId: INDEX_ID,
      projectPath: '/Volumes/data2/app/nop-entropy-wt/nop-entropy-master/nop-code/nop-code-service',
    },
    token,
    300_000,
  );
  if (!build.ok) throw new Error(`triggerFullIndex failed: ${JSON.stringify(build.errors)}`);

  for (let i = 0; i < 50; i++) {
    await sleep(3000);
    const prepared = await rpc<{ total: number }>(
      BASE_URL,
      'NopCodeSymbol__searchSymbols',
      { indexId: INDEX_ID, offset: 0, limit: 1 },
      token,
    );
    if (prepared.ok && (prepared.data?.total ?? 0) > 0) return;
    if (i % 10 === 9) console.log(`index warming: ${(i + 1) * 3}s, total=${prepared.data?.total}`);
  }
  throw new Error('Index still empty 150s after triggerFullIndex');
}

export default async function typeHierarchySpec(ft: FtLike) {
  // in-page fetch needs a same-origin document first
  await settle();
  await safeGoto(ft, baseUrl() + '/#/auth/login');
  const token = await loginRpc();
  await ensureIndexPrepared(token);

  // RPC: super 方向类型层级
  const superResp = await rpc<{
    symbol: { name: string; qualifiedName: string };
    superTypes: unknown[];
  }>(
    BASE_URL,
    'NopCodeSymbol__getTypeHierarchy',
    {
      indexId: INDEX_ID,
      qualifiedName: 'io.nop.code.service.impl.CodeIndexService',
      direction: 'super',
      maxDepth: 3,
    },
    token,
  );
  if (!superResp.ok || !superResp.data) {
    throw new Error('super hierarchy failed: ' + JSON.stringify(superResp));
  }
  if (superResp.data.symbol.name !== 'CodeIndexService') {
    throw new Error(`symbol name mismatch: ${superResp.data.symbol.name}`);
  }
  if (superResp.data.superTypes === undefined) throw new Error('superTypes undefined');

  // RPC: sub 方向类型层级
  const subResp = await rpc<{ symbol: { name: string }; subTypes: unknown[] }>(
    BASE_URL,
    'NopCodeSymbol__getTypeHierarchy',
    {
      indexId: INDEX_ID,
      qualifiedName: 'io.nop.code.service.api.ICodeIndexService',
      direction: 'sub',
      maxDepth: 2,
    },
    token,
  );
  if (!subResp.ok || !subResp.data) {
    throw new Error('sub hierarchy failed: ' + JSON.stringify(subResp));
  }
  if (subResp.data.symbol.name !== 'ICodeIndexService') {
    throw new Error(`symbol name mismatch: ${subResp.data.symbol.name}`);
  }
  if (subResp.data.subTypes === undefined) throw new Error('subTypes undefined');

  // RPC: 不存在的类型正常返回
  const missingResp = await rpc(
    BASE_URL,
    'NopCodeSymbol__getTypeHierarchy',
    {
      indexId: INDEX_ID,
      qualifiedName: 'com.nonexistent.FooBar',
      direction: 'both',
      maxDepth: 5,
    },
    token,
  );
  if (!missingResp.ok) throw new Error('nonexistent type query failed: ' + JSON.stringify(missingResp));

  // 浏览器: 打开类型层级页面
  if (!(await login(ft))) return;
  await safeGoto(ft, baseUrl() + '/#/type-hierarchy-main');
  const opened = await retryEvalTrue(
    ft,
    `Boolean(document.querySelector('[data-field="qualifiedName"] input, [data-field="qualifiedName"] textarea, #qualifiedName-control'))`,
    20_000,
  );
  if (!opened) throw new Error('type hierarchy query form not visible');
}
