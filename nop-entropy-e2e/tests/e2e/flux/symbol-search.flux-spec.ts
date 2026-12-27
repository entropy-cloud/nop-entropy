/**
 * Migration of packages/nop-code-e2e/tests/symbol-search.spec.ts to flux-test
 * (roadmap W3 pilot / W4). RPC cases run over Node fetch; browser cases
 * interact with the symbol search page through ft DOM-compat locators.
 *
 * Requires: backend via scripts/e2e-server.sh code start (default port 8081 —
 * override BASE_URL).
 */
import { baseUrl, safeEvaluate, safeGoto, settle, BASE_URL, FtLike, login, loginRpc, rpc, retryEvalTrue, sleep } from './_shared';

const INDEX_ID = 'nop-code-e2e';

interface SymbolSearchResult {
  total: number;
  items: { name: string; kind: string; qualifiedName?: string }[];
}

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
    { indexId: INDEX_ID, projectPath: '/Volumes/data2/app/nop-entropy-wt/nop-entropy-master/nop-code/nop-code-service' },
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

export default async function symbolSearchSpec(ft: FtLike) {
  // in-page fetch needs a same-origin document first
  await settle();
  await safeGoto(ft, baseUrl() + '/#/auth/login');
  // beforeAll 等价：登录 + 索引自举（dev H2 内存库每次启动为空）
  const token = await loginRpc();
  await ensureIndexPrepared(token);

  // RPC: 分页查询符号
  const page1 = await rpc<SymbolSearchResult>(
    BASE_URL,
    'NopCodeSymbol__searchSymbols',
    { indexId: INDEX_ID, query: 'CodeIndex', offset: 0, limit: 10 },
    token,
  );
  if (!page1.ok || !page1.data) throw new Error('searchSymbols failed: ' + JSON.stringify(page1));
  if (page1.data.total <= 0) throw new Error('expected total > 0');
  if (page1.data.items.length <= 0) throw new Error('expected items > 0');
  // Search contract: substring filter over name/qualifiedName with NO relevance
  // ranking (CodeQueryService.findSymbolsPage issues no ORDER BY), so row order is
  // arbitrary and varies between index builds — asserting items[0] made this spec
  // flaky (it passed 2026-12-27 21:19 only by index-order luck). Assert the filter
  // itself instead: every returned symbol must contain the query in name or
  // qualifiedName. This still fails loudly if the query is ignored or the filter
  // breaks (a no-filter result page would be full of non-matching symbols).
  const violating = page1.data.items.filter(
    (i) => !i.name.includes('CodeIndex') && !(i.qualifiedName ?? '').includes('CodeIndex'),
  );
  if (violating.length > 0) {
    throw new Error(
      `search results violate query filter: ${violating.map((i) => `${i.name} (${i.qualifiedName ?? '?'})`).join(', ')}`,
    );
  }

  // RPC: 分页查询第二页
  const page2 = await rpc<SymbolSearchResult>(
    BASE_URL,
    'NopCodeSymbol__searchSymbols',
    { indexId: INDEX_ID, offset: 1, limit: 1 },
    token,
  );
  if (!page2.ok || !page2.data) throw new Error('searchSymbols p2 failed: ' + JSON.stringify(page2));
  if (page2.data.total <= 1) throw new Error('expected total > 1');
  if (page2.data.items.length !== 1) throw new Error(`expected 1 item on page 2, got ${page2.data.items.length}`);

  // 浏览器: 打开符号搜索页面
  if (!(await login(ft))) return;
  await safeGoto(ft, `${BASE_URL}/#/NopCodeSymbol-main?indexId=${INDEX_ID}`);
  const formVisible = await retryEvalTrue(
    ft,
    `Boolean(document.querySelector('[data-field="filter_query"] input, [data-field="filter_query"] textarea, #filter_query-control'))`,
    20_000,
  );
  if (!formVisible) throw new Error('symbol search query form not visible');

  // 浏览器: 按关键词检索符号
  await ft.evaluate(
    `(function(){
      const field=document.querySelector('[data-field="filter_query"]');
      const input=field&&(field.querySelector('input:not([type="checkbox"]):not([type="radio"]),textarea')||document.querySelector('#filter_query-control'));
      if(!input)throw new Error('query input not found');
      const setter=Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype,'value');
      setter.set.call(input,'CodeIndexService');
      input.dispatchEvent(new Event('input',{bubbles:true}));
    })()`,
  );
  await ft.evaluate(
    `(function(){
      const scope=document.querySelector('.nop-crud')||document.querySelector('main')||document;
      const btn=Array.from(scope.querySelectorAll('button')).find(b=>/^搜索$|^查询$/.test((b.textContent||'').trim()));
      if(btn){btn.click();return;}
      const field=document.querySelector('[data-field="filter_query"]');
      const input=field&&field.querySelector('input');
      if(input){input.dispatchEvent(new KeyboardEvent('keydown',{key:'Enter',bubbles:true}));}
    })()`,
  );
  const tableHasData = await retryEvalTrue(
    ft,
    `Boolean(document.querySelector('.nop-crud tbody tr td, [data-slot="table-body"] tr td'))`,
    20_000,
  );
  if (!tableHasData) throw new Error('result table has no data rows after search');

  // 浏览器: 查看符号详情
  await ft.evaluate(
    `(function(){
      const btn=Array.from(document.querySelectorAll('button,a')).find(b=>(b.textContent||'').includes('查看详情'));
      if(!btn)throw new Error('view-detail button not found');
      btn.click();
    })()`,
  );
  const detailVisible = await retryEvalTrue(
    ft,
    `Boolean(Array.from(document.querySelectorAll('*')).find(e=>e.children.length===0&&(e.textContent||'').includes('符号详情')))`,
    15_000,
  );
  if (!detailVisible) throw new Error('symbol detail panel not visible');
}
