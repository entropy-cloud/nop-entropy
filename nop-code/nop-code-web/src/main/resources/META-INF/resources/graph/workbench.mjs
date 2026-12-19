/**
 * nop-code 图工作台（WI12，plan 2635 Phase 2）：按模块分区的资源依赖图渲染。
 * 底座页——WI13 全景/血缘视图、WI14 覆盖矩阵、WI15 缺口看板在同一工作流上迭代。
 *
 * ?stub=1 时使用内置样例数据（无后端的静态冒烟验证用），真实部署不带该参数。
 */
import cytoscape from './vendor/cytoscape.esm.min.mjs';
import {
  ENDPOINTS, ROOT_PARTITION, toElements, mergeElements, advanceCursor,
  applyGaps, traceHighlight, pageUrl, validateGaps, toDetail, toFocusElements,
  toGapBoard,
  moduleColorClass, MODULE_PALETTE, toDeltaMatrix, toImpactView, checkMaxHops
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
    // WI13：模块调色板 + 非 base Delta 层线型（cytoscape 不读页面 CSS，必须在
    // init 样式表内定义——closure audit 审出 silent no-op 后补齐，plan 2637）
    { selector: 'node.mod-root', style: { 'background-color': '#b08' } },
    ...MODULE_PALETTE.map((c, i) => ({
      selector: `node.mod-${i}`,
      style: { 'background-color': c }
    })),
    { selector: 'edge.nonbase', style: { 'line-style': 'dashed', 'line-color': '#7a5' } },
    { selector: 'edge', style: { width: 1.5, 'line-color': '#9ab', 'curve-style': 'haystack' } },
    { selector: 'edge[resolved = false]', style: { 'line-style': 'dashed', 'line-color': '#c66' } },
    { selector: 'edge.heuristic', style: { 'line-style': 'dotted' } },
    { selector: 'edge.traced', style: { width: 4, 'line-color': '#e80', 'z-index': 10 } },
    { selector: 'node.traced', style: { 'background-color': '#e80' } }
  ],
  layout: { name: 'cose', animate: false }
});

// 诊断/冒烟句柄（browser-use 冒烟驱动节点 tap 用；无行为副作用）
window.__graph = cy;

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
  // WI13：模块着色 + 非 base Delta 层虚线（plan 2637 Phase 2）
  for (const el of fresh) {
    const ele = cy.getElementById(el.data.id);
    if (el.data.kind === 'node' && el.data.moduleId)
      ele.addClass(moduleColorClass(el.data.moduleId));
    if (el.data.kind !== 'node' && el.data.deltaLayer && el.data.deltaLayer !== 'base')
      ele.addClass('nonbase');
  }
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

// ---- WI13：legend / 血缘聚焦 / 全息卡 ----

function renderLegend(moduleIds) {
  const legend = document.getElementById('legend');
  legend.innerHTML = '';
  const mk = (cls, label) => {
    const span = document.createElement('span');
    span.className = 'legend-item ' + cls;
    span.textContent = label;
    return span;
  };
  for (const m of moduleIds)
    legend.appendChild(mk(moduleColorClass(m), m));
}

let savedPanorama = null;

async function focusTrace() {
  const from = document.getElementById('trace-from').value.trim();
  const to = document.getElementById('trace-to').value.trim();
  if (!from || !to) {
    showError('trace: from/to node ids are required');
    return;
  }
  const url = `${ENDPOINTS.trace}?indexId=${encodeURIComponent(state.indexId)}`
    + `&fromPath=${encodeURIComponent(from)}&toPath=${encodeURIComponent(to)}&k=1&maxHops=8`;
  const paths = await doFetch(url);
  const focus = toFocusElements(paths);
  if (focus.elements.length === 0) {
    $status.textContent = 'trace: no path found';
    return;
  }
  if (!savedPanorama) {
    savedPanorama = cy.elements().jsons();
  }
  cy.elements().remove();
  cy.add(focus.elements);
  cy.layout({ name: 'grid', animate: false }).run();
  cy.elements().addClass('traced');
  document.getElementById('btn-unfocus').style.display = 'inline-block';
  $status.textContent = `血缘聚焦：${focus.nodeIds.size} 节点 / ${focus.edgeIds.size} 边（每跳 provenance 见卡片）`;
}

function unfocus() {
  if (savedPanorama) {
    cy.elements().remove();
    cy.add(savedPanorama);
    cy.layout({ name: 'cose', animate: false }).run();
    cy.fit();
    savedPanorama = null;
  }
  cy.elements().removeClass('traced');
  document.getElementById('btn-unfocus').style.display = 'none';
  $status.textContent = 'panorama';
}

async function showDetail(nodeId) {
  const url = `${ENDPOINTS.detail}?indexId=${encodeURIComponent(state.indexId)}`
    + `&path=${encodeURIComponent(nodeId)}&limit=100`;
  const detail = toDetail(await doFetch(url));
  const panel = document.getElementById('detail');
  const rows = [];
  rows.push(`<div class="detail-title">${nodeId}</div>`);
  rows.push('<div class="detail-sub">出边 ' + detail.outEdges.length + ' / 入边 ' + detail.inEdges.length + '</div>');
  for (const e of detail.outEdges)
    rows.push(`<div>→ ${e.toPath} <span class="tag">${e.edgeType}</span>${e.deltaLayer && e.deltaLayer !== 'base' ? `<span class="tag delta">${e.deltaLayer}</span>` : ''}${e.resolved ? '' : '<span class="tag unresolved">unresolved</span>'}</div>`);
  for (const e of detail.inEdges)
    rows.push(`<div>← ${e.fromPath} <span class="tag">${e.edgeType}</span></div>`);
  if (detail.fields.length > 0) {
    rows.push('<div class="detail-sub">字段（全息卡）</div>');
    rows.push('<table class="fields"><tr><th>name</th><th>kind</th></tr>'
      + detail.fields.map(f => `<tr><td>${f.name}</td><td>${f.kind}</td></tr>`).join('') + '</table>');
  } else if (detail.roots.length > 0) {
    rows.push('<div class="detail-sub">模型符号</div>');
    rows.push(detail.roots.map(r => `<div>${r.kind} ${r.name}</div>`).join(''));
  } else {
    rows.push('<div class="detail-sub">无模型符号（该资源未经模型适配器产出符号）</div>');
  }
  panel.innerHTML = rows.join('');
  panel.style.display = 'block';
}

// ---- WI15：知识缺口看板（诚实信封；复用角标同源 gapsRaw，审查 ②）----

async function loadGapBoard() {
  let raw = state.gapsRaw;
  if (!raw) {
    raw = await doFetch(`${ENDPOINTS.gaps}?indexId=${encodeURIComponent(state.indexId)}`);
    state.gapsRaw = raw;
  }
  const b = toGapBoard(raw);
  const box = document.getElementById('gap-box');
  const head = `<div class="detail-sub">信封：unresolved=${b.summary.unresolvedCount} · `
    + `heuristic=${b.summary.heuristicCount} · `
    + (b.summary.provenComplete ? '' : '<span class="tag unresolved">provenComplete=false（静态分析盲区，不宣称完整）</span>')
    + '</div>';
  const unresTable = b.unresolved.length === 0
    ? '<div class="empty-note">无未解析引用</div>'
    : '<table class="fields"><tr><th>from</th><th>to</th><th>edgeType</th><th>extractor</th><th>layer</th></tr>'
      + b.unresolved.map(u => `<tr class="gap-row" data-from="${u.fromPath}" data-to="${u.toPath}">`
        + `<td>${u.fromPath}</td><td>${u.toPath}</td><td>${u.edgeType}</td><td>${u.extractorId}</td><td>${u.deltaLayer}</td></tr>`).join('')
      + '</table>';
  const heurTable = b.heuristic.length === 0
    ? '<div class="empty-note">无 heuristic 近似边</div>'
    : '<table class="fields"><tr><th>from</th><th>to</th><th>extractor</th></tr>'
      + b.heuristic.map(h2 => `<tr><td>${h2.fromPath}</td><td>${h2.toPath}</td><td>${h2.extractorId}</td></tr>`).join('')
      + '</table>';
  box.innerHTML = head + '<div class="detail-sub">未解析引用</div>' + unresTable
    + '<div class="detail-sub">heuristic 近似边</div>' + heurTable;
  box.querySelectorAll('.gap-row').forEach(tr => {
    tr.addEventListener('click', () => {
      // unresolved 边的 toPath 可能是 bizObjName（非 VFS 路径），不可图上高亮——显式说明
      cy.elements().removeClass('traced');
      const from = cy.getElementById(tr.dataset.from);
      if (from.nonempty()) {
        from.addClass('traced');
        showDetail(tr.dataset.from).catch(e => showError(e.message));
      } else {
        $status.textContent = `缺口行：${tr.dataset.from} → ${tr.dataset.to}（目标非 VFS 路径或不在当前分区，不可图上高亮）`;
      }
    });
  });
}

// ---- WI14：Delta 覆盖矩阵面板 + 影响分析面板（可折叠底部抽屉）----

function toggleDrawer() {
  const d = document.getElementById('drawer');
  d.style.display = d.style.display === 'block' ? 'none' : 'block';
}

async function loadMatrix() {
  const url = `${ENDPOINTS.matrix}?indexId=${encodeURIComponent(state.indexId)}&limit=100`;
  const m = toDeltaMatrix(await doFetch(url));
  const box = document.getElementById('matrix-box');
  if (m.rows.length === 0) {
    box.innerHTML = '<div class="empty-note">无 Delta 覆盖边（该索引未含 _delta 层）</div>';
    return;
  }
  const head = '<tr><th>basePath</th>' + m.layers.map(l => `<th>${l}</th>`).join('') + '</tr>';
  const body = m.rows.map(r => {
    let t = `<tr class="matrix-row" data-path="${r.basePath}"><td class="bp">${r.basePath}</td>`;
    for (const l of m.layers) {
      const c = r.cells[l];
      t += c
        ? `<td>${c.resolved ? '覆盖' : '<span class="tag unresolved">unresolved</span>'}</td>`
        : '<td>·</td>';
    }
    return t + '</tr>';
  }).join('');
  box.innerHTML = `<table class="fields matrix">${head}${body}</table>`
    + `<div class="detail-sub">共 ${m.rows.length} 行 / 覆盖边总数 ${m.total}</div>`;
  box.querySelectorAll('.matrix-row').forEach(tr => {
    tr.addEventListener('click', () => {
      cy.elements().removeClass('traced');
      const n = cy.getElementById(tr.dataset.path);
      if (n.nonempty()) {
        n.addClass('traced');
        cy.getElementById(n.id()).connectedEdges().addClass('traced');
      }
    });
  });
}

async function loadImpact() {
  const path = document.getElementById('impact-path').value.trim();
  const direction = document.getElementById('impact-dir').value;
  const maxHops = parseInt(document.getElementById('impact-hops').value, 10) || 6;
  if (!path)
    throw new Error('impact: path is required');
  checkMaxHops(maxHops); // 前端镜像 fail-fast，不等后端
  const url = `${ENDPOINTS.impact}?indexId=${encodeURIComponent(state.indexId)}`
    + `&path=${encodeURIComponent(path)}&direction=${direction}&maxHops=${maxHops}`;
  const v = toImpactView(await doFetch(url), direction);
  const box = document.getElementById('impact-box');
  if (v.nodes.length === 0) {
    box.innerHTML = '<div class="empty-note">无受影响节点（该方向无可达依赖）</div>';
  } else {
    box.innerHTML = `<div class="detail-sub">${v.semantics} · riskLevel=${v.riskLevel == null ? '(n/a)' : v.riskLevel}</div>`
      + '<table class="fields"><tr><th>node</th><th>depth</th></tr>'
      + v.nodes.map(n => `<tr class="impact-row" data-path="${n.nodeId}"><td>${n.nodeId}</td><td>${n.depth == null ? '(n/a)' : n.depth}</td></tr>`).join('')
      + '</table>';
    box.querySelectorAll('.impact-row').forEach(tr => {
      tr.addEventListener('click', () => {
        showDetail(tr.dataset.path).catch(e => showError(e.message));
      });
    });
  }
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
const STUB_DETAIL = {
  path: 'file:/demo/meta.xmeta',
  outEdges: [],
  inEdges: [{
    fromPath: 'file:/demo/demo.xbiz', toPath: 'file:/demo/meta.xmeta#data',
    edgeType: 'ORM_REF', deltaLayer: 'base', resolved: true, extractorId: 'orm-ref-v1'
  }],
  symbols: [
    { id: '1', kind: 'XDSL_META', name: 'meta', qualifiedName: 'meta', parentId: null },
    { id: '2', kind: 'FIELD', name: 'data', qualifiedName: 'meta.data', parentId: '1' },
    { id: '3', kind: 'FIELD', name: 'name', qualifiedName: 'meta.name', parentId: '1' }
  ]
};
const STUB_MATRIX = {
  total: 3,
  rows: [
    { basePath: 'file:/demo/meta.xmeta', overrides: [
      { layer: 'L001', layerPriority: 1, fromPath: 'file:/demo/_delta/L001/child.xmeta', resolved: true },
      { layer: 'L002', layerPriority: 2, fromPath: 'file:/demo/_delta/L002/child.xmeta', resolved: true }] },
    { basePath: 'file:/demo/orphan.xmeta', overrides: [
      { layer: 'L001', layerPriority: 1, fromPath: 'file:/demo/_delta/L001/orphan.xmeta', resolved: false }] }
  ]
};
const STUB_IMPACT = {
  direction: 'down',
  impactedNodes: [
    { nodeId: 'file:/demo/demo.xbiz', depth: 1 },
    { nodeId: 'file:/demo/demo.view.xml', depth: 2 },
    { nodeId: 'file:/demo/demo.page.yaml', depth: 3 }
  ],
  riskLevel: 'MEDIUM'
};
const STUB_GAPS = {
  unresolvedEdges: [{ fromPath: 'file:/demo/demo.view.xml', toPath: 'demoX', edgeType: 'BIZ_REF',
    extractorId: 'flux-view-edge-v1', deltaLayer: 'base' }],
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
  if (url.startsWith(ENDPOINTS.matrix)) return STUB_MATRIX;
  if (url.startsWith(ENDPOINTS.impact)) {
    const q = new URLSearchParams(url.split('?')[1]);
    return { ...STUB_IMPACT, direction: q.get('direction') || 'down' };
  }
  if (url.startsWith(ENDPOINTS.detail)) return STUB_DETAIL;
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
  // WI13：路径查询 → 聚焦子图视图（trace() 的就地高亮由聚焦视图覆盖）
  document.getElementById('btn-trace').addEventListener('click', () =>
    focusTrace().catch(e => showError(e.message)));
  document.getElementById('btn-unfocus').addEventListener('click', () =>
    unfocus());
  document.getElementById('btn-drawer').addEventListener('click', () =>
    toggleDrawer());
  document.getElementById('btn-matrix').addEventListener('click', () =>
    loadMatrix().catch(e => showError(e.message)));
  document.getElementById('btn-impact').addEventListener('click', () =>
    loadImpact().catch(e => showError(e.message)));
  document.getElementById('btn-gaps').addEventListener('click', () =>
    loadGapBoard().catch(e => showError(e.message)));
  cy.on('tap', 'node', evt => {
    showDetail(evt.target.id()).catch(e => showError(e.message));
  });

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
    renderLegend(modules);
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
