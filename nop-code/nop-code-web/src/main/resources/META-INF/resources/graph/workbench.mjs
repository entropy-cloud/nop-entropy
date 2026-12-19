/**
 * nop-code 图工作台（WI12，plan 2635 Phase 2）：按模块分区的资源依赖图渲染。
 * 底座页——WI13 全景/血缘视图、WI14 覆盖矩阵、WI15 缺口看板在同一工作流上迭代。
 *
 * ?stub=1 时使用内置样例数据（无后端的静态冒烟验证用），真实部署不带该参数。
 */
import cytoscape from './vendor/cytoscape.esm.min.mjs';
import {
  ENDPOINTS, ROOT_PARTITION, toElements, mergeElements, advanceCursor,
  applyGaps, traceHighlight, pageUrl, validateGaps
} from './lib/data.js';

const params = new URLSearchParams(location.search);
const STUB = params.get('stub') === '1';

const state = {
  indexId: params.get('indexId') || '',
  moduleId: null,
  cursor: null,
  existingKeys: new Set(),
  gaps: null
};

const cy = cytoscape({
  container: document.getElementById('graph'),
  style: [
    { selector: 'node', style: {
      label: 'data(label)', 'background-color': '#5b8bd0',
      color: '#233', 'font-size': 10, 'text-valign': 'bottom' } },
    { selector: "node[moduleId = '(root)']", style: { 'background-color': '#b08' } },
    { selector: 'edge', style: { width: 1.5, 'line-color': '#9ab', 'curve-style': 'haystack' } },
    { selector: 'edge[resolved = false]', style: { 'line-style': 'dashed', 'line-color': '#c66' } },
    { selector: 'edge.heuristic', style: { 'line-style': 'dotted' } },
    { selector: 'edge.traced', style: { width: 4, 'line-color': '#e80', 'z-index': 10 } },
    { selector: 'node.traced', style: { 'background-color': '#e80' } }
  ],
  layout: { name: 'cose', animate: false }
});

const $status = document.getElementById('status');
const $error = document.getElementById('error');
const $gaps = document.getElementById('gaps-badge');

function showError(msg) {
  // 无静默跳过：契约缺字段/请求失败显式报错，不渲染空图假装成功
  $error.textContent = msg;
  $error.style.display = 'block';
}

async function api(url) {
  const res = await fetch(url, { credentials: 'include' });
  if (!res.ok)
    throw new Error(`${url} -> HTTP ${res.status}`);
  return res.json();
}

async function loadModules() {
  const modules = await doFetch(`${ENDPOINTS.modules}?indexId=${encodeURIComponent(state.indexId)}`);
  const sel = document.getElementById('module');
  sel.innerHTML = '';
  for (const m of modules) {
    const opt = document.createElement('option');
    opt.value = m;
    opt.textContent = m;
    sel.appendChild(opt);
  }
  return modules;
}

async function loadPartition(reset) {
  if (reset) {
    state.cursor = null;
    state.existingKeys = new Set();
    cy.elements().remove();
  }
  const url = pageUrl(state.indexId, state.moduleId, state.cursor, 100);
  const page = await doFetch(url);
  const fresh = mergeElements(state.existingKeys, page);
  cy.add(fresh);
  cy.layout({ name: 'cose', animate: false }).run();
  state.cursor = advanceCursor(page);
  $status.textContent = `${state.moduleId}: ${cy.nodes().length} nodes / ${cy.edges().length} edges`
    + (state.cursor ? ' (more pages available — click 展开)' : '');
  refreshGapsBadge();
}

async function refreshGapsBadge() {
  // 诚实信封契约（nop-code.md）：gaps 字段不得省略
  try {
    const gaps = await doFetch(`${ENDPOINTS.gaps}?indexId=${encodeURIComponent(state.indexId)}`);
    const g = applyGaps(state, validateGaps(gaps));
    $gaps.textContent = `gaps: unresolved=${g.unresolvedCount} heuristic=${g.heuristicCount}`
      + (g.provenComplete ? '' : ' · provenComplete=false');
    $gaps.style.display = 'inline-block';
  } catch (e) {
    showError(`getGraphGaps failed: ${e.message}`);
  }
}

async function expand() {
  if (!state.cursor)
    return;
  await loadPartition(false);
}

async function trace() {
  const from = document.getElementById('trace-from').value.trim();
  const to = document.getElementById('trace-to').value.trim();
  if (!from || !to) {
    showError('trace: from/to node ids are required');
    return;
  }
  const url = `${ENDPOINTS.trace}?indexId=${encodeURIComponent(state.indexId)}`
    + `&fromPath=${encodeURIComponent(from)}&toPath=${encodeURIComponent(to)}&k=1&maxHops=8`;
  const paths = await doFetch(url);
  cy.elements().removeClass('traced');
  const hl = traceHighlight(paths);
  if (hl.nodes.size === 0) {
    $status.textContent = 'trace: no path found';
    return;
  }
  for (const id of hl.nodes) {
    const n = cy.getElementById(id);
    if (n.nonempty()) n.addClass('traced');
  }
  for (const id of hl.edges) {
    const e = cy.getElementById(id);
    if (e.nonempty()) e.addClass('traced');
  }
  $status.textContent = `trace: highlighted ${hl.nodes.size} nodes / ${hl.edges.size} edges`;
}

// ---- stub 数据（静态冒烟；字段形状与真实 DTO 一致）----
const STUB_MODULES = ['demo-mod', ROOT_PARTITION];
const STUB_PAGE = () => ({
  moduleId: STUB_MODULES[0],
  nextCursor: state.cursor ? null : 'file:/demo/view.xml',
  nodes: state.cursor ? [{
    nodeId: 'file:/demo/meta.xmeta#data', moduleId: 'demo-mod',
    outEdges: [], inEdges: [{
      fromPath: 'file:/demo/demo.xbiz', toPath: 'file:/demo/meta.xmeta#data',
      edgeType: 'ORM_REF', deltaLayer: 'base', resolved: true, extractorId: 'orm-ref-v1'
    }]
  }] : [
    {
      nodeId: 'file:/demo/demo.page.yaml', moduleId: 'demo-mod',
      outEdges: [{
        fromPath: 'file:/demo/demo.page.yaml', toPath: 'file:/demo/demo.view.xml',
        edgeType: 'INCLUDE', deltaLayer: 'base', resolved: true, extractorId: 'resource-dep-index-v1'
      }], inEdges: []
    },
    {
      nodeId: 'file:/demo/demo.view.xml', moduleId: 'demo-mod',
      outEdges: [{
        fromPath: 'file:/demo/demo.view.xml', toPath: 'file:/demo/demo.xbiz#demoQuery',
        edgeType: 'BIZ_REF', deltaLayer: 'base', resolved: false, extractorId: 'flux-view-edge-v1'
      }], inEdges: []
    },
    {
      nodeId: 'file:/demo/meta.xmeta', moduleId: 'demo-mod',
      outEdges: [], inEdges: []
    }
  ]
});
const STUB_GAPS = {
  unresolvedEdges: [{ fromPath: 'file:/demo/demo.view.xml', toPath: 'demoX', edgeType: 'BIZ_REF' }],
  heuristicEdges: [],
  summary: { unresolvedCount: 1, heuristicCount: 0, provenComplete: false }
};

function stubApi(url) {
  if (url.startsWith(ENDPOINTS.modules)) return STUB_MODULES;
  if (url.startsWith(ENDPOINTS.gaps)) return STUB_GAPS;
  if (url.startsWith(ENDPOINTS.page)) {
    const q = new URLSearchParams(url.split('?')[1]);
    state.cursor = q.get('cursor');
    return STUB_PAGE();
  }
  if (url.startsWith(ENDPOINTS.trace)) {
    return [{
      nodeIds: ['file:/demo/demo.page.yaml', 'file:/demo/demo.view.xml', 'file:/demo/demo.xbiz#demoQuery'],
      hops: [{
        from: 'file:/demo/demo.page.yaml', to: 'file:/demo/demo.view.xml',
        edgeType: 'INCLUDE', weight: 2, deltaLayer: 'base', extractorId: 'resource-dep-index-v1',
        resolved: true, implicit: undefined
      }],
      totalWeight: 4
    }];
  }
  throw new Error('stub: unknown endpoint ' + url);
}

const doFetch = STUB ? stubApi : api;

async function init() {
  document.getElementById('btn-load').addEventListener('click', async () => {
    state.indexId = document.getElementById('index-id').value.trim();
    if (!state.indexId) {
      showError('indexId is required');
      return;
    }
    try {
      const sel = document.getElementById('module');
      if (sel.options.length === 0)
        await loadModules();
      state.moduleId = sel.value;
      await loadPartition(true);
    } catch (e) { showError(e.message); }
  });
  document.getElementById('btn-expand').addEventListener('click', () =>
    expand().catch(e => showError(e.message)));
  document.getElementById('btn-trace').addEventListener('click', () =>
    trace().catch(e => showError(e.message)));

  try {
    const modules = STUB ? await doFetch(ENDPOINTS.modules + '?indexId=stub') : await loadModules();
    const sel = document.getElementById('module');
    if (sel.options.length === 0) {
      for (const m of modules) {
        const opt = document.createElement('option');
        opt.value = m;
        opt.textContent = m;
        sel.appendChild(opt);
      }
    }
    state.moduleId = sel.value;
    if (STUB) {
      state.indexId = 'stub';
      await loadPartition(true);
    } else {
      $status.textContent = 'ready';
    }
  } catch (e) {
    showError(e.message);
  }
}

init();
