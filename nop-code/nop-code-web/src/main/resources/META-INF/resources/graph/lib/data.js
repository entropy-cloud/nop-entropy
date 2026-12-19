/**
 * nop-code 图工作台数据层（WI12，plan 2635 Phase 2）。
 *
 * 纯函数、零依赖，可被 node --test 直接 import（graph/test/data.test.mjs）。
 * 响应契约与后端 NopCodeResourceGraphBizModel DTO 一一对应：
 *   getResourceGraphModules -> ["mod-a", "(root)", ...]
 *   getResourceGraphPage    -> { moduleId, nodes:[{nodeId,moduleId,outEdges,inEdges}], nextCursor }
 *     每条边: { fromPath,toPath,edgeType,deltaLayer,layerPriority,resolved,heuristic,extractorId }
 *   findTracePath           -> [ { nodeIds:[...], hops:[{from,to,edgeType,weight,...}], totalWeight } ]
 *   getGraphGaps            -> { unresolvedEdges, heuristicEdges, summary:{unresolvedCount,heuristicCount,provenComplete} }
 */

// REST 端点（与 docs-for-ai/03-modules/nop-code.md 图工作台段保持一致；
// 形状 /r/{bizObj}__{method}，参数名与 BizModel @Name 对齐）
export const ENDPOINTS = {
  modules: '/r/NopCodeResourceGraph__getResourceGraphModules',
  detail: '/r/NopCodeResourceGraph__getResourceNodeDetail',
  matrix: '/r/NopCodeResourceGraph__getDeltaMatrix',
  impact: '/r/NopCodeResourceGraph__getTraceImpact',
  page: '/r/NopCodeResourceGraph__getResourceGraphPage',
  trace: '/r/NopCodeResourceGraph__findTracePath',
  gaps: '/r/NopCodeResourceGraph__getGraphGaps'
};

export const ROOT_PARTITION = '(root)';

/** 显式失败（无静默跳过）：响应缺契约字段时抛错，页面显示错误横幅而非渲染空图 */
export function validatePage(page) {
  if (!page || typeof page !== 'object')
    throw new Error('getResourceGraphPage: response is not an object');
  if (!Array.isArray(page.nodes))
    throw new Error('getResourceGraphPage: missing nodes[]');
  for (const n of page.nodes) {
    if (!n || typeof n.nodeId !== 'string')
      throw new Error('getResourceGraphPage: node missing nodeId');
    if (n.outEdges !== undefined && !Array.isArray(n.outEdges))
      throw new Error('getResourceGraphPage: node.outEdges is not an array');
  }
  return page;
}

export function validateGaps(gaps) {
  if (!gaps || typeof gaps !== 'object' || !gaps.summary
    || typeof gaps.summary.provenComplete !== 'boolean')
    throw new Error('getGraphGaps: missing summary.provenComplete (honest envelope)');
  return gaps;
}

/** 单条边在 cytoscape elements 中的确定性 key */
export function edgeKey(e) {
  return [e.fromPath, e.toPath, e.edgeType, e.deltaLayer || '', e.extractorId || ''].join('|');
}

/**
 * 分区页 DTO -> cytoscape elements（节点 + 出边/入边，按键去重）。
 * resolved=false 的边照常入图（诚实信封：可见的盲区），样式层据 resolved 区分。
 */
export function toElements(page) {
  validatePage(page);
  const elements = [];
  const nodeIds = new Set();
  const edgeIds = new Set();
  for (const n of page.nodes) {
    if (nodeIds.has(n.nodeId))
      continue;
    nodeIds.add(n.nodeId);
    elements.push({
      data: {
        id: n.nodeId,
        label: shortName(n.nodeId),
        moduleId: n.moduleId === undefined || n.moduleId === null ? ROOT_PARTITION : n.moduleId,
        kind: 'node'
      }
    });
  }
  const addEdge = (e) => {
    if (!e || typeof e.fromPath !== 'string' || typeof e.toPath !== 'string')
      throw new Error('getResourceGraphPage: edge missing fromPath/toPath');
    const key = edgeKey(e);
    if (edgeIds.has(key))
      return;
    edgeIds.add(key);
    elements.push({
      data: {
        id: key,
        source: e.fromPath,
        target: e.toPath,
        edgeType: e.edgeType,
        deltaLayer: e.deltaLayer,
        resolved: e.resolved !== false,
        extractorId: e.extractorId
      }
    });
  };
  for (const n of page.nodes) {
    for (const e of n.outEdges || [])
      addEdge(e);
    for (const e of n.inEdges || [])
      addEdge(e);
  }
  // 端点合成：边可指向本页未出现的节点（fragment/跨分区目标），
  // cytoscape 要求端点存在——补占位节点（synthetic=true）
  const ensureNode = (id) => {
    if (!id || nodeIds.has(id))
      return;
    nodeIds.add(id);
    elements.push({
      data: {
        id,
        label: shortName(id),
        moduleId: ROOT_PARTITION,
        kind: 'node',
        synthetic: true
      }
    });
  };
  for (const el of elements) {
    if (el.data.kind !== 'node') {
      ensureNode(el.data.source);
      ensureNode(el.data.target);
    }
  }
  return elements;
}

/** 懒展开：把新页 elements 并入已有集合，返回仅新增的部分（按键去重） */
export function mergeElements(existingKeys, page) {
  const fresh = [];
  for (const el of toElements(page)) {
    if (existingKeys.has(el.data.id))
      continue;
    existingKeys.add(el.data.id);
    fresh.push(el);
  }
  return fresh;
}

/** 游标推进：nextCursor 为 null/缺省表示分区取完 */
export function advanceCursor(page) {
  validatePage(page);
  return page.nextCursor == null ? null : page.nextCursor;
}

/** 诚实信封：gaps 汇总（UI 不得省略） */
export function applyGaps(state, gaps) {
  validateGaps(gaps);
  // WI15（审查 ②）：保留完整 payload 供看板复用——角标与看板一次请求
  state.gapsRaw = gaps;
  state.gaps = {
    unresolvedCount: gaps.summary.unresolvedCount,
    heuristicCount: gaps.summary.heuristicCount,
    provenComplete: gaps.summary.provenComplete
  };
  return state.gaps;
}

/** k 最短路结果 -> 高亮集合（节点 id 集 + 边 key 集） */
export function traceHighlight(paths) {
  if (!Array.isArray(paths))
    throw new Error('findTracePath: response is not an array');
  if (paths.length === 0)
    return { nodes: new Set(), edges: new Set() };
  const best = paths[0];
  const nodes = new Set(best.nodeIds);
  const edges = new Set();
  for (const hop of best.hops || []) {
    edges.add(edgeKey({
      fromPath: hop.from, toPath: hop.to,
      edgeType: hop.edgeType, deltaLayer: hop.deltaLayer,
      extractorId: hop.extractorId
    }));
  }
  return { nodes, edges };
}

function shortName(path) {
  const idx = path.lastIndexOf('/');
  return idx >= 0 ? path.substring(idx + 1) : path;
}

/** 组装分区页请求 URL（显式参数，便于测试与后端契约比对） */
export function pageUrl(indexId, moduleId, cursor, limit) {
  if (!indexId) throw new Error('indexId is required');
  if (!moduleId) throw new Error('moduleId is required (partitioned exit, no full fetch)');
  const q = new URLSearchParams({ indexId, moduleId });
  if (cursor) q.set('cursor', cursor);
  if (limit) q.set('limit', String(limit));
  return `${ENDPOINTS.page}?${q.toString()}`;
}


// ---- WI13（plan 2637）：着色 / 血缘聚焦 / 全息卡 ----

/** 模块调色板（确定性：moduleId -> 色号），(root) 固定品红 */
export const MODULE_PALETTE = ['#4e79a7', '#f28e2b', '#59a14f', '#e15759', '#76b7b2',
  '#edc948', '#af7aa1', '#ff9da7', '#9c755f', '#bab0ac'];

/** moduleId -> 调色板 class 名（mod-0..mod-9；确定性哈希，跨会话稳定） */
export function moduleColorClass(moduleId) {
  if (moduleId === ROOT_PARTITION)
    return 'mod-root';
  let h = 0;
  const str = String(moduleId || '');
  for (let i = 0; i < str.length; i++)
    h = (h * 31 + str.charCodeAt(i)) >>> 0;
  return 'mod-' + (h % MODULE_PALETTE.length);
}

/**
 * 节点全息卡响应（getResourceNodeDetail）-> 卡片视图模型。
 * 契约：path/outEdges/inEdges/symbols 必填（数组）；字段符号 = kind 含 FIELD 的符号。
 * 符号树为可选空（无模型符号的资源是合法空态，UI 显式文案）。
 */
export function toDetail(detail) {
  if (!detail || typeof detail !== 'object')
    throw new Error('getResourceNodeDetail: response is not an object');
  if (typeof detail.path !== 'string')
    throw new Error('getResourceNodeDetail: missing path');
  for (const key of ['outEdges', 'inEdges', 'symbols']) {
    if (!Array.isArray(detail[key]))
      throw new Error('getResourceNodeDetail: missing ' + key + '[]');
  }
  const fields = detail.symbols.filter(s => s && String(s.kind).includes('FIELD'));
  const roots = detail.symbols.filter(s => s && !String(s.kind).includes('FIELD'));
  return {
    path: detail.path,
    outEdges: detail.outEdges,
    inEdges: detail.inEdges,
    symbols: detail.symbols,
    fields,
    roots
  };
}

/**
 * findTracePath 结果 -> 聚焦子图元素（首条路径的节点 + 每跳边）。
 * hops[].deltaLayer/extractorId 为可选键（后端仅边 attrs 非 null 时携带，审查裁定 ②）。
 */
export function toFocusElements(paths) {
  const hl = traceHighlight(paths);
  if (hl.nodes.size === 0)
    return { elements: [], nodeIds: hl.nodes, edgeIds: hl.edges };
  const best = paths[0];
  const elements = [];
  const nodeIds = new Set();
  for (const id of best.nodeIds) {
    nodeIds.add(id);
    elements.push({ data: { id, label: shortName(id), kind: 'node', traced: true } });
  }
  for (const hop of best.hops || []) {
    elements.push({
      data: {
        id: edgeKey({ fromPath: hop.from, toPath: hop.to, edgeType: hop.edgeType,
          deltaLayer: hop.deltaLayer, extractorId: hop.extractorId }),
        source: hop.from,
        target: hop.to,
        edgeType: hop.edgeType,
        deltaLayer: hop.deltaLayer == null ? '(n/a)' : hop.deltaLayer,
        extractorId: hop.extractorId == null ? '(n/a)' : hop.extractorId,
        weight: hop.weight,
        resolved: hop.resolved !== false,
        kind: 'edge',
        traced: true
      }
    });
  }
  return { elements, nodeIds, edgeIds: hl.edges };
}

/** getTraceImpact 硬上限镜像（后端 max-trace-hops|12，前端 fail-fast 不等后端） */
export const MAX_TRACE_HOPS = 12;

/**
 * getDeltaMatrix 响应 -> 行列模型。
 * 契约：rows 数组（basePath/overrides）；overrides 内 layer/fromPath/resolved；
 * total 数字。resolved=false 的覆盖保留（诚实信封，UI 显 unresolved 标记）。
 */
export function toDeltaMatrix(matrix) {
  if (!matrix || typeof matrix !== 'object')
    throw new Error('getDeltaMatrix: response is not an object');
  if (!Array.isArray(matrix.rows))
    throw new Error('getDeltaMatrix: missing rows[]');
  if (typeof matrix.total !== 'number')
    throw new Error('getDeltaMatrix: missing total');
  const layers = [];
  const viewRows = matrix.rows.map(r => {
    if (!r || typeof r.basePath !== 'string' || !Array.isArray(r.overrides))
      throw new Error('getDeltaMatrix: row missing basePath/overrides');
    const cells = {};
    for (const ov of r.overrides) {
      if (!ov || typeof ov.layer !== 'string')
        throw new Error('getDeltaMatrix: override missing layer');
      if (!layers.includes(ov.layer))
        layers.push(ov.layer);
      cells[ov.layer] = { resolved: ov.resolved !== false, fromPath: ov.fromPath,
        layerPriority: ov.layerPriority };
    }
    return { basePath: r.basePath, cells };
  });
  layers.sort();
  return { rows: viewRows, layers, total: matrix.total };
}

/**
 * getTraceImpact 响应 -> 影响面板视图模型。
 * direction 仅 up|down（非法值显式抛错，对齐后端 fail-fast）；impactedNodes 的
 * depth 为可选键（后端非 ImpactedNode 回退分支无 depth，审查 ④）。
 */
export function toImpactView(impact, direction) {
  if (direction !== 'up' && direction !== 'down')
    throw new Error('impact: direction must be up|down, got: ' + direction);
  if (!impact || typeof impact !== 'object' || !Array.isArray(impact.impactedNodes))
    throw new Error('getTraceImpact: missing impactedNodes[]');
  const nodes = impact.impactedNodes.map(n => {
    if (!n || typeof n.nodeId !== 'string')
      throw new Error('getTraceImpact: node missing nodeId');
    return { nodeId: n.nodeId, depth: n.depth == null ? null : n.depth };
  });
  return {
    direction,
    // down（字段→页面找被影响者）= 后端 upstream 列表（WI9 方向语义）
    semantics: direction === 'down'
      ? 'down = 沿依赖方向找被影响者（字段→页面）'
      : 'up = 反向找依赖源（页面→字段）',
    nodes,
    riskLevel: impact.riskLevel == null ? null : impact.riskLevel
  };
}

/** 前端镜像 fail-fast：maxHops 超硬上限直接抛错（不等后端） */
export function checkMaxHops(maxHops) {
  if (maxHops != null && (maxHops < 1 || maxHops > MAX_TRACE_HOPS))
    throw new Error('impact: maxHops exceeds hard cap ' + MAX_TRACE_HOPS + ': ' + maxHops);
}

/**
 * getGraphGaps 响应 -> 缺口看板视图模型（WI15/plan 2639）。
 * 契约：summary.provenComplete 必为 boolean 且恒 false——true 显式抛错（诚实信封
 * 不允许宣称完整）；unresolved 项 5 keys（from/to/edgeType/extractorId/deltaLayer）；
 * heuristic 项 3 keys（from/to/extractorId——响应无 edgeType/deltaLayer，审查 ①）。
 */
export function toGapBoard(gaps) {
  validateGaps(gaps);
  if (gaps.summary.provenComplete === true)
    throw new Error('getGraphGaps: provenComplete=true violates the honest envelope contract');
  if (!Array.isArray(gaps.unresolvedEdges) || !Array.isArray(gaps.heuristicEdges))
    throw new Error('getGraphGaps: missing unresolvedEdges[]/heuristicEdges[]');
  const unresolved = gaps.unresolvedEdges.map(e => {
    for (const k of ['fromPath', 'toPath', 'edgeType', 'extractorId'])
      if (!e || typeof e[k] !== 'string')
        throw new Error('getGraphGaps: unresolved item missing ' + k);
    return { fromPath: e.fromPath, toPath: e.toPath, edgeType: e.edgeType,
      extractorId: e.extractorId, deltaLayer: e.deltaLayer == null ? '(n/a)' : e.deltaLayer };
  });
  const heuristic = gaps.heuristicEdges.map(e => {
    for (const k of ['fromPath', 'toPath', 'extractorId'])
      if (!e || typeof e[k] !== 'string')
        throw new Error('getGraphGaps: heuristic item missing ' + k);
    return { fromPath: e.fromPath, toPath: e.toPath, extractorId: e.extractorId };
  });
  return { unresolved, heuristic,
    summary: { unresolvedCount: gaps.summary.unresolvedCount,
      heuristicCount: gaps.summary.heuristicCount,
      provenComplete: gaps.summary.provenComplete } };
}
