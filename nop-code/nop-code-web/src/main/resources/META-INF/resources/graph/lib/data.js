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
